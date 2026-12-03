package com.aiagent.agent.context;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.properties.AppProperties.ConversationProperties;
import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.conversation.service.ConversationCacheService;
import com.aiagent.agent.conversation.service.ConversationQueryService;
import com.aiagent.agent.conversation.service.ConversationSummaryService;
import com.aiagent.agent.conversation.service.ToolSummaryBuilder;
import com.aiagent.agent.conversation.service.ToolSummaryCodec;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;
import com.aiagent.agent.llm.model.ThinkingMode;
import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.observability.management.ObservedStage;
import com.aiagent.agent.observability.management.RuntimeObservationRecorder;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.model.TaskStartResult;
import com.aiagent.agent.tool.service.ToolCallComparisonKeyGenerator;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

/** 检查采集挂在真实阶段入口，轮次明确且成功、异常、取消都使用同一节点。 */
class ContextStageCaptureTests {
    private final RuntimeObservationRecorder recorder = mock(RuntimeObservationRecorder.class);
    private final ContextCompressionPlanner planner = mock(ContextCompressionPlanner.class);
    private final FullContextSummaryProcessor summary = mock(FullContextSummaryProcessor.class);
    private final AgentExecutionContext context = mock(AgentExecutionContext.class);
    private final ObservedStage stage = new ObservedStage("task", "CONTEXT_COMPRESS", 7, null);
    private ModelContextManager manager;

    /** 压缩执行用明确可控依赖，不请求外部模型或修改线程调度。 */
    @BeforeEach
    void prepareManager() {
        manager = new ModelContextManager(mock(ModelContextBudgetService.class), planner,
            mock(ToolInteractionCollapseProcessor.class), summary, mock(ToolSummaryBuilder.class),
            mock(ToolSummaryCodec.class));
        manager.setObservationRecorder(recorder);
        when(context.getTaskId()).thenReturn("task");
        when(context.getMessages()).thenReturn(List.of(LlmMessage.user("测试问题")));
        when(recorder.startStage("task", "CONTEXT_COMPRESS", 7)).thenReturn(stage);
    }

    /** 未触发压缩保留预算观察，但不会发出RUNNING执行事件。 */
    @Test
    void withinBudgetOnlyRecordsExplicitNotApplied() {
        when(planner.plan(any())).thenReturn(new ContextCompressionPlan(100, 1000, List.of()));
        manager.prepareRequest(context, List.of(), ThinkingMode.FAST, 7);
        verify(recorder).contextNotApplied("task", 7, 100, 1000);
        verify(recorder, never()).startStage(anyString(), anyString(), any());
    }

    /** 成功收口保留调用方传入的轮次，不读取可变执行计数猜测。 */
    @Test
    void compressionSuccessKeepsOriginalStageAndRound() {
        prepareCompression();
        manager.prepareRequest(context, List.of(), ThinkingMode.FAST, 7);
        verify(recorder).startStage("task", "CONTEXT_COMPRESS", 7);
        verify(recorder).finishContext(stage, "SUCCEEDED", null, 1500, 500, 1000);
    }

    /** 采集安全分类，业务异常原样传播，不泄漏异常正文到观测调用。 */
    @Test
    void compressionFailureClosesStageWithoutChangingBusinessException() {
        prepareCompression();
        when(summary.summarize(any(), any())).thenThrow(new IllegalStateException("秘密正文只供原业务处理"));
        assertThatThrownBy(() -> manager.prepareRequest(context, List.of(), ThinkingMode.FAST, 7))
            .isInstanceOf(IllegalStateException.class).hasMessage("秘密正文只供原业务处理");
        verify(recorder).finishContext(stage, "FAILED", "CONTEXT_COMPRESSION_FAILED", 1500, null, 1000);
    }

    /** 取消不混入普通失败，后续主流程仍接收原始取消信号。 */
    @Test
    void compressionCancellationIsAnIndependentTerminal() {
        prepareCompression();
        when(summary.summarize(any(), any())).thenThrow(new CancellationException("取消测试"));
        assertThatThrownBy(() -> manager.prepareRequest(context, List.of(), ThinkingMode.FAST, 7))
            .isInstanceOf(CancellationException.class);
        verify(recorder).finishContext(stage, "CANCELLED", "CANCELLED", 1500, null, 1000);
    }

    /** 上下文仍在读取时取消，开始节点必须已经登记并使用同一节点收口。 */
    @Test
    void reactivePreparationIsVisibleBeforeCompletionAndClosesOnCancel() {
        ProblemContextService problems = mock(ProblemContextService.class);
        AgentExecutionContextBuilder builder = builder(problems);
        AgentTaskEntity task = task();
        ObservedStage preparation = new ObservedStage("task", "CONTEXT_PREPARE", null, null);
        when(recorder.startStage("task", "CONTEXT_PREPARE", null)).thenReturn(preparation);
        when(problems.loadReactive(any(), eq(task))).thenReturn(Mono.never());
        var subscription = builder.buildContextReactive(new UserRequestContext("tenant", "user"),
            new TaskStartResult(task, null, null, null, false)).subscribe();
        verify(recorder).startStage("task", "CONTEXT_PREPARE", null);
        subscription.dispose();
        verify(recorder).finishStage(preparation, "CANCELLED", "CANCELLED");
        verify(recorder, never()).finishStage(preparation, "SUCCEEDED", null);
    }

    /** 构造响应式数据源时同步抛出的异常也必须关闭阶段，不能永久遗留RUNNING。 */
    @Test
    void reactiveSourceConstructionFailureStillClosesPreparation() {
        ProblemContextService problems = mock(ProblemContextService.class);
        AgentExecutionContextBuilder builder = builder(problems);
        AgentTaskEntity task = task();
        ObservedStage preparation = new ObservedStage("task", "CONTEXT_PREPARE", null, null);
        when(recorder.startStage("task", "CONTEXT_PREPARE", null)).thenReturn(preparation);
        when(problems.loadReactive(any(), eq(task))).thenThrow(new IllegalStateException("原始内部错误"));
        assertThatThrownBy(() -> builder.buildContextReactive(new UserRequestContext("tenant", "user"),
            new TaskStartResult(task, null, null, null, false)).block()).isInstanceOf(IllegalStateException.class);
        verify(recorder).finishStage(preparation, "FAILED", "CONTEXT_PREPARATION_FAILED");
    }

    /** 压缩计划、模型摘要与压缩后的估值明确配置，便于核对观测边界。 */
    private void prepareCompression() {
        when(planner.plan(any())).thenReturn(new ContextCompressionPlan(1500, 1000,
            List.of(ContextCompressionStage.FULL_SUMMARY)), new ContextCompressionPlan(500, 1000, List.of()));
        when(planner.fits(any())).thenReturn(false, false, true);
        when(summary.summarize(any(), any())).thenReturn(new LlmRequest(List.of(LlmMessage.user("摘要")),
            List.of(), ThinkingMode.FAST));
    }

    /** 数据源依赖使用独立mock，测试不触碰Redis和数据库。 */
    private AgentExecutionContextBuilder builder(ProblemContextService problems) {
        ObjectMapper json = new ObjectMapper();
        AgentExecutionContextBuilder builder = new AgentExecutionContextBuilder(mock(ConversationCacheService.class),
            mock(ConversationQueryService.class), mock(ConversationSummaryService.class), new ConversationProperties(),
            new ToolCallProperties(), new ToolCallComparisonKeyGenerator(json), new ContextTokenEstimator(),
            new ToolSummaryCodec(json), Clock.systemUTC());
        builder.setProblemContextService(problems);
        builder.setObservationRecorder(recorder);
        return builder;
    }

    /** 任务模式通过明确问题归属进入排障上下文，不用默认模式猜测。 */
    private AgentTaskEntity task() {
        AgentTaskEntity task = new AgentTaskEntity();
        task.setId("task");
        task.setConversationId("conversation");
        task.setProblemId("problem");
        return task;
    }
}
