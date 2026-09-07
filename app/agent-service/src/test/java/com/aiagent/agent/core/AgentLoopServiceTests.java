package com.aiagent.agent.core;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.config.properties.AppProperties.AgentTaskProperties;
import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.config.properties.AppProperties.ToolExecutionProperties;
import com.aiagent.agent.config.task.AgentExecutionScheduler;
import com.aiagent.agent.config.tool.ToolExecutionScheduler;
import com.aiagent.agent.conversation.enums.ConversationMode;
import com.aiagent.agent.llm.Llm;
import com.aiagent.agent.llm.model.LlmChunk;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;
import com.aiagent.agent.llm.model.ThinkingMode;
import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.problem.service.EvidenceRegistrationService;
import com.aiagent.agent.problem.service.FinalAnswerProtocolService;
import com.aiagent.agent.problem.service.FinalReasonGateService;
import com.aiagent.agent.task.event.AgentTaskEvent;
import com.aiagent.agent.task.event.AgentTaskEventType;
import com.aiagent.agent.task.model.AnswerClaim;
import com.aiagent.agent.task.service.ToolExecutionLifecycleService;
import com.aiagent.agent.tool.api.ToolInvocationTarget;
import com.aiagent.agent.tool.api.ToolRuntime;
import com.aiagent.agent.tool.model.PreparedToolExecution;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolCallLimitTracker;
import com.aiagent.agent.tool.model.ToolDefinition;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.model.ToolResultStatus;
import com.aiagent.agent.tool.service.ToolBatchDependencyPlanner;
import com.aiagent.agent.tool.service.ToolCallComparisonKeyGenerator;
import com.aiagent.agent.tool.service.ToolResultFormatter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 验证 Agent 主循环只依赖模型和工具运行时领域接口。 */
@ExtendWith(MockitoExtension.class)
class AgentLoopServiceTests {

    @Mock
    private Llm llm;
    @Mock
    private ToolRuntime toolRuntime;
    @Mock
    private ToolExecutionLifecycleService lifecycleService;
    @Mock
    private EvidenceRegistrationService evidenceRegistrationService;
    @Mock
    private FinalAnswerProtocolService finalAnswerProtocolService;
    @Mock
    private FinalReasonGateService finalReasonGateService;

    private ToolCallProperties toolCallProperties;
    private ToolExecutionScheduler toolExecutionScheduler;
    private AgentExecutionScheduler agentExecutionScheduler;
    private AgentLoopService agentLoop;

    @BeforeEach
    void setUp() {
        // 1、创建有界执行器；2、准备统一工具结果依赖；3、组装领域接口主循环。
        toolCallProperties = new ToolCallProperties();
        toolCallProperties.setRetryInterval(Duration.ZERO);
        ToolExecutionProperties executionProperties = new ToolExecutionProperties();
        toolExecutionScheduler = new ToolExecutionScheduler(executionProperties, new SimpleMeterRegistry());
        agentExecutionScheduler = new AgentExecutionScheduler(new AgentTaskProperties(), new SimpleMeterRegistry());
        lenient().when(toolRuntime.listExternalTools()).thenReturn(List.of());
        lenient().when(toolRuntime.listInternalTools()).thenReturn(List.of());
        lenient().when(toolRuntime.listTerminalTools()).thenReturn(List.of());
        lenient().when(toolRuntime.isInternalTool(anyString())).thenReturn(false);
        lenient().when(evidenceRegistrationService.registerSuccessfulEvidence(
            anyString(), anyString(), anyLong(), any()))
            .thenReturn(List.of());
        lenient().when(finalReasonGateService.hasAcceptedFinalReason(anyString())).thenReturn(true);
        lenient().when(finalAnswerProtocolService.validate(anyString(), anyString(), any(), anyString()))
            .thenReturn(new FinalAnswerProtocolService.ValidatedAnswer("已记录。",
                List.of(new AnswerClaim(1, "LIMITATION", "已记录。", List.of()))));
        agentLoop = createAgentLoop(executionProperties);
    }

    @AfterEach
    void tearDown() {
        // 1、关闭工具线程池；2、关闭任务线程池，避免测试线程影响其他用例。
        toolExecutionScheduler.close();
        agentExecutionScheduler.close();
    }

    @Test
    void shouldCompleteWithoutToolCallThroughDomainModel() {
        // 1、模型返回文本块；2、主循环发送最终事件；3、验证没有工具执行。
        when(llm.stream(anyString(), anyInt(), any(LlmRequest.class))).thenReturn(
            Flux.just(LlmChunk.text("服务当前正常。"), LlmChunk.completed(List.of())));

        List<AgentTaskEvent> events = new ArrayList<>();
        agentLoop.runMainLoop(knowledgeContext("检查服务状态"), events::add);

        assertThat(events).extracting(AgentTaskEvent::getType).containsExactly(
            AgentTaskEventType.TASK_STARTED, AgentTaskEventType.CONTENT_DELTA,
            AgentTaskEventType.TASK_COMPLETED);
        assertThat(events.get(2).getAnswer()).isEqualTo("服务当前正常。");
        verify(toolRuntime, never()).execute(anyString(), anyString(), anyLong(), anyInt(), any());
    }

    @Test
    void shouldCompleteToolRoundBeforeCallingModelAgain() {
        // 1、模型调用工具；2、等待工具完成；3、模型生成回答。
        ToolCall call = new ToolCall("call-1", "function", "service_status", "{}");
        ToolDefinition definition = new ToolDefinition("service_status", "查询服务状态", "{\"type\":\"object\"}");
        when(toolRuntime.listExternalTools()).thenReturn(List.of(definition));
        when(toolRuntime.prepareExecutions(any())).thenReturn(List.of(
            PreparedToolExecution.executable(call, noOpTarget(), "{}", "schema-hash")));
        when(toolRuntime.execute(anyString(), any(), anyLong(), anyInt(), any()))
            .thenReturn(ToolExecutionResult.success(call.id(), call.name(), ToolResultStatus.SUCCESS,
                "工具执行成功", new ObjectMapper().createObjectNode().put("status", "UP"), 1));
        when(llm.stream(anyString(), anyInt(), any(LlmRequest.class))).thenReturn(
            Flux.just(LlmChunk.completed(List.of(call))),
            Flux.just(LlmChunk.text("服务当前正常。"), LlmChunk.completed(List.of())));

        List<AgentTaskEvent> events = new ArrayList<>();
        agentLoop.runMainLoop(knowledgeContext("检查服务状态"), events::add);

        assertThat(events).extracting(AgentTaskEvent::getType)
            .contains(AgentTaskEventType.TOOL_CALL_STARTED, AgentTaskEventType.TOOL_CALL_COMPLETED)
            .endsWith(AgentTaskEventType.TASK_COMPLETED);
        verify(toolRuntime).prepareExecutions(any());
        verify(toolRuntime).execute(anyString(), any(), anyLong(), anyInt(), any());
    }

    @Test
    void shouldNotifyModelWhenToolCatalogIsUnavailable() {
        // 1、工具目录读取失败；2、主循环回填结构化失败信息；
        // 3、模型在无工具模式下完成回答。
        when(toolRuntime.listExternalTools()).thenThrow(
            AgentException.dependencyUnavailable("工具服务暂时不可用"));
        when(llm.stream(anyString(), anyInt(), any(LlmRequest.class))).thenAnswer(invocation -> {
            LlmRequest request = invocation.getArgument(2);
            assertThat(request.messages()).anySatisfy(message ->
                assertThat(message.content()).contains("工具注册表结构化结果"));
            return Flux.just(LlmChunk.text("当前无法确认服务状态。"), LlmChunk.completed(List.of()));
        });

        List<AgentTaskEvent> events = new ArrayList<>();
        agentLoop.runMainLoop(knowledgeContext("检查服务状态"), events::add);

        assertThat(events.get(events.size() - 1).getType()).isEqualTo(AgentTaskEventType.TASK_COMPLETED);
    }

    @Test
    void shouldKeepInternalToolBoundaryInsideRuntime() {
        // 1、准备内部结束工具；2、由运行时执行；
        // 3、验证主循环不直接依赖内部工具实现。
        ToolCall call = new ToolCall("call-outcome", "function", "submitTaskOutcome",
            "{\"outcome\":\"NO_CONCLUSION\",\"reason\":\"信息不足\"}");
        ToolDefinition definition = new ToolDefinition("submitTaskOutcome", "提交任务结果", "{}");
        when(toolRuntime.listInternalTools()).thenReturn(List.of(definition));
        when(toolRuntime.isInternalTool("submitTaskOutcome")).thenReturn(true);
        when(toolRuntime.prepareExecutions(any())).thenReturn(List.of(
            PreparedToolExecution.executable(call, noOpTarget(), call.arguments(), "internal")));
        when(toolRuntime.execute(anyString(), any(), anyLong(), anyInt(), any()))
            .thenReturn(ToolExecutionResult.success(call.id(), call.name(), ToolResultStatus.SUCCESS,
                "任务结果已接受", new ObjectMapper().createObjectNode()
                    .put("accepted", true).put("outcome", "NO_CONCLUSION"), 1));
        when(llm.stream(anyString(), anyInt(), any(LlmRequest.class))).thenReturn(
            Flux.just(LlmChunk.completed(List.of(call))), Flux.just(LlmChunk.text("已记录。"),
                LlmChunk.completed(List.of())));

        List<AgentTaskEvent> events = new ArrayList<>();
        agentLoop.runMainLoop(problemContext("请判断是否能解决"), events::add);

        assertThat(events.get(events.size() - 1).getType()).isEqualTo(AgentTaskEventType.TASK_COMPLETED);
        verify(toolRuntime).execute(anyString(), any(), anyLong(), anyInt(), any());
    }

    @Test
    void shouldUpgradeThinkingOnlyAfterDeterministicProtocolSignal() {
        // 1、首轮用 FAST 返回未声明结论；2、协议重试升级为 DEEP；
        // 3、完成内部结果工具并生成回答。
        when(finalReasonGateService.hasAcceptedFinalReason("task-problem")).thenReturn(false);
        ToolDefinition entryDefinition = new ToolDefinition("findServiceEntry", "定位服务入口", "{}");
        ToolDefinition extraDefinition = new ToolDefinition("queryServiceLogs", "查询服务日志", "{}");
        when(toolRuntime.listExternalTools()).thenReturn(List.of(entryDefinition, extraDefinition));
        ToolCall call = new ToolCall("call-outcome", "function", "submitTaskOutcome",
            "{\"outcome\":\"NO_CONCLUSION\",\"reason\":\"信息不足\"}");
        ToolDefinition definition = new ToolDefinition("submitTaskOutcome", "提交任务结果", "{}");
        when(toolRuntime.listInternalTools()).thenReturn(List.of(definition));
        when(toolRuntime.isInternalTool("submitTaskOutcome")).thenReturn(true);
        when(toolRuntime.prepareExecutions(any())).thenReturn(List.of(
            PreparedToolExecution.executable(call, noOpTarget(), call.arguments(), "internal")));
        when(toolRuntime.execute(anyString(), any(), anyLong(), anyInt(), any()))
            .thenReturn(ToolExecutionResult.success(call.id(), call.name(), ToolResultStatus.SUCCESS,
                "任务结果已接受", new ObjectMapper().createObjectNode()
                    .put("accepted", true).put("outcome", "NO_CONCLUSION"), 1));
        AtomicInteger modelRounds = new AtomicInteger();
        List<ThinkingMode> modes = new ArrayList<>();
        List<List<String>> visibleTools = new ArrayList<>();
        when(llm.stream(anyString(), anyInt(), any(LlmRequest.class))).thenAnswer(invocation -> {
            LlmRequest request = invocation.getArgument(2);
            modes.add(request.thinkingMode());
            visibleTools.add(request.tools().stream().map(ToolDefinition::name).toList());
            if (modelRounds.getAndIncrement() == 0) {
                return Flux.just(LlmChunk.text("先分析"), LlmChunk.completed(List.of()));
            }
            if (modelRounds.get() == 2) {
                return Flux.just(LlmChunk.completed(List.of(call)));
            }
            return Flux.just(LlmChunk.text("已记录。"), LlmChunk.completed(List.of()));
        });

        List<AgentTaskEvent> events = new ArrayList<>();
        agentLoop.runMainLoop(problemContext("请判断是否能解决"), events::add);

        assertThat(modes).containsExactly(ThinkingMode.FAST, ThinkingMode.DEEP, ThinkingMode.DEEP);
        assertThat(visibleTools.get(0)).containsExactly("findServiceEntry", "submitTaskOutcome");
        assertThat(events.get(events.size() - 1).getType()).isEqualTo(AgentTaskEventType.TASK_COMPLETED);
    }

    private AgentLoopService createAgentLoop(ToolExecutionProperties executionProperties) {
        return new AgentLoopService(llm, toolRuntime, toolCallProperties, executionProperties,
            toolExecutionScheduler, agentExecutionScheduler, lifecycleService, evidenceRegistrationService,
            finalAnswerProtocolService, finalReasonGateService, new ToolResultFormatter(new ObjectMapper()),
            new ToolBatchDependencyPlanner());
    }

    private ToolInvocationTarget noOpTarget() {
        return (arguments, context) -> "{}";
    }

    private AgentExecutionContext knowledgeContext(String content) {
        return new AgentExecutionContext("task-knowledge", "conversation-test", 1L, 2L,
            List.of(LlmMessage.system("系统约束"), LlmMessage.user(content)), ConversationMode.KNOWLEDGE,
            null, null, 0, System.nanoTime(), limitTracker());
    }

    private AgentExecutionContext problemContext(String content) {
        return new AgentExecutionContext("task-problem", "conversation-test", 1L, 2L,
            List.of(LlmMessage.system("系统约束"), LlmMessage.user(content)), "problem-1", "executor-1", 1,
            System.nanoTime(), limitTracker());
    }

    private ToolCallLimitTracker limitTracker() {
        return new ToolCallLimitTracker(toolCallProperties,
            new ToolCallComparisonKeyGenerator(new ObjectMapper()));
    }
}
