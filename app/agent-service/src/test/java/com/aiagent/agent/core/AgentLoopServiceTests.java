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
import com.aiagent.agent.observability.HarnessLogCapture;
import com.aiagent.agent.problem.service.EvidenceRegistrationService;
import com.aiagent.agent.problem.service.FinalReasonGateService;
import com.aiagent.agent.task.event.AgentTaskEvent;
import com.aiagent.agent.task.event.AgentTaskEventType;
import com.aiagent.agent.task.enums.TaskOutcome;
import com.aiagent.agent.task.service.ToolExecutionLifecycleService;
import com.aiagent.agent.task.service.TaskFailureAnswerService;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
    void shouldCompleteChatResponseWithoutRetry() {
        // 1、首轮分块返回 CHAT 协议；2、只把 answer 字段流式发给用户；3、验证只调用一次模型。
        when(llm.stream(anyString(), anyInt(), any(LlmRequest.class))).thenReturn(
            Flux.just(LlmChunk.text("{\"intent\":\"CHAT\",\"answer\":\"你好，我可以"),
                LlmChunk.text("帮你排查问题。\"}"),
                LlmChunk.completed(List.of())));

        List<AgentTaskEvent> events = new ArrayList<>();
        agentLoop.runMainLoop(problemContext("你好"), events::add);

        assertThat(events).extracting(AgentTaskEvent::getType).containsExactly(
            AgentTaskEventType.TASK_STARTED, AgentTaskEventType.CONTENT_DELTA,
            AgentTaskEventType.CONTENT_DELTA, AgentTaskEventType.TASK_COMPLETED);
        assertThat(events.get(1).getContent()).isEqualTo("你好，我可以");
        assertThat(events.get(2).getContent()).isEqualTo("帮你排查问题。");
        assertThat(events.get(3).getAnswer()).isEqualTo("你好，我可以帮你排查问题。");
        assertThat(events.get(3).getModelRequestCount()).isEqualTo(1);
        verify(llm).stream(anyString(), anyInt(), any(LlmRequest.class));
        verify(toolRuntime, never()).execute(anyString(), anyString(), anyLong(), anyInt(), any());
    }

    @Test
    void shouldStreamChatResponseAfterAnyProblemModelRound() {
        // 1、先完成一轮普通工具调用；2、下一轮返回 CHAT 协议；3、确认闲聊仍按增量流式输出。
        ToolCall call = new ToolCall("call-entry", "function", "findServiceEntry", "{}");
        ToolDefinition definition = new ToolDefinition("findServiceEntry", "定位服务入口", "{}");
        when(toolRuntime.listExternalTools()).thenReturn(List.of(definition));
        when(toolRuntime.prepareExecutions(any())).thenReturn(List.of(
            PreparedToolExecution.executable(call, noOpTarget(), "{}", "schema-hash")));
        when(toolRuntime.execute(anyString(), any(), anyLong(), anyInt(), any()))
            .thenReturn(ToolExecutionResult.success(call.id(), call.name(), ToolResultStatus.SUCCESS,
                "入口已定位", new ObjectMapper().createObjectNode().put("service", "order"), 1));
        when(llm.stream(anyString(), anyInt(), any(LlmRequest.class))).thenReturn(
            Flux.just(LlmChunk.completed(List.of(call))),
            Flux.just(LlmChunk.text("{\"intent\":\"CHAT\",\"answer\":\"继续聊"),
                LlmChunk.text("天也可以。\"}"), LlmChunk.completed(List.of())));

        List<AgentTaskEvent> events = new ArrayList<>();
        agentLoop.runMainLoop(problemContext("先定位入口"), events::add);

        assertThat(events).extracting(AgentTaskEvent::getType)
            .containsSubsequence(AgentTaskEventType.TOOL_CALL_COMPLETED,
                AgentTaskEventType.CONTENT_DELTA, AgentTaskEventType.CONTENT_DELTA,
                AgentTaskEventType.TASK_COMPLETED);
        assertThat(events.stream().filter(event -> event.getType() == AgentTaskEventType.CONTENT_DELTA)
            .map(AgentTaskEvent::getContent).reduce("", String::concat)).isEqualTo("继续聊天也可以。");
    }

    @Test
    void shouldStreamProblemAnswerBeforeCompletion() {
        // 1、结束工具已经通过证据闭环；2、模型返回自然语言增量；3、按原顺序流式发送并收口。
        AgentExecutionContext context = problemContext("请输出已确认结果");
        context.acceptTaskOutcome(TaskOutcome.UNABLE_TO_CONFIRM, null);
        String expectedAnswer = "当前证据不足，暂时无法确认根因。\n\n建议补充日志后继续排查。";
        when(llm.stream(anyString(), anyInt(), any(LlmRequest.class))).thenReturn(
            Flux.just(LlmChunk.text("当前证据不足，暂时无法确认根因。"),
                LlmChunk.text("\n\n建议补充日志后继续排查。"), LlmChunk.completed(List.of())));

        List<AgentTaskEvent> events = new ArrayList<>();
        agentLoop.runMainLoop(context, events::add);

        assertThat(events).extracting(AgentTaskEvent::getType)
            .startsWith(AgentTaskEventType.TASK_STARTED, AgentTaskEventType.CONTENT_DELTA)
            .endsWith(AgentTaskEventType.TASK_COMPLETED);
        String actualAnswer = events.stream()
            .filter(event -> event.getType() == AgentTaskEventType.CONTENT_DELTA)
            .map(AgentTaskEvent::getContent)
            .reduce("", String::concat);
        assertThat(actualAnswer).isEqualTo(expectedAnswer);
        assertThat(events.get(events.size() - 1).getAnswer()).isEqualTo(expectedAnswer);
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
        try (HarnessLogCapture capture = new HarnessLogCapture()) {
            agentLoop.runMainLoop(knowledgeContext("检查服务状态"), events::add);
            assertThat(capture.events().stream().map(event -> event.path("event").asText()).toList())
                .containsSubsequence("MODEL_ROUND_STARTED", "MODEL_ROUND_FINISHED", "TOOL_BATCH_STARTED",
                    "TOOL_PENDING", "TOOL_RUNNING", "TOOL_RESULT_COLLECTED", "TOOL_BATCH_FINISHED",
                    "MODEL_ROUND_STARTED", "MODEL_ROUND_FINISHED");
            assertThat(capture.events("TOOL_RESULT_COLLECTED")).singleElement().satisfies(event -> {
                assertThat(event.path("toolCallId").asText()).isEqualTo("call-1");
                assertThat(event.path("modelRequestNumber").asInt()).isEqualTo(1);
                assertThat(event.path("status").asText()).isEqualTo("SUCCESS");
            });
        }

        assertThat(events).extracting(AgentTaskEvent::getType)
            .contains(AgentTaskEventType.TOOL_CALL_STARTED, AgentTaskEventType.TOOL_CALL_COMPLETED)
            .endsWith(AgentTaskEventType.TASK_COMPLETED);
        verify(toolRuntime).prepareExecutions(any());
        verify(toolRuntime).execute(anyString(), any(), anyLong(), anyInt(), any());
    }

    @Test
    void shouldLogStoppedBatchWithoutClaimingResultsWereAppended() {
        // 1、模型返回重复调用编号；2、批次校验失败；3、确认没有虚假屏障。
        ToolCall call = new ToolCall("duplicate", "function", "service_status", "{}");
        when(llm.stream(anyString(), anyInt(), any(LlmRequest.class)))
            .thenReturn(Flux.just(LlmChunk.completed(List.of(call, call))));
        try (HarnessLogCapture capture = new HarnessLogCapture()) {
            assertThatThrownBy(() -> agentLoop.runMainLoop(knowledgeContext("检查服务状态"), event -> { }))
                .isInstanceOf(AgentException.class);
            assertThat(capture.events("TOOL_BATCH_STOPPED")).hasSize(1);
            assertThat(capture.events("TOOL_BATCH_FINISHED")).isEmpty();
            assertThat(capture.events("MODEL_ROUND_STARTED")).hasSize(1);
        }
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
            "{\"outcome\":\"UNABLE_TO_CONFIRM\",\"reason\":\"信息不足\"}");
        ToolDefinition definition = new ToolDefinition("submitTaskOutcome", "提交任务结果", "{}");
        when(toolRuntime.listInternalTools()).thenReturn(List.of(definition));
        when(toolRuntime.isInternalTool("submitTaskOutcome")).thenReturn(true);
        when(toolRuntime.prepareExecutions(any())).thenReturn(List.of(
            PreparedToolExecution.executable(call, noOpTarget(), call.arguments(), "internal")));
        when(toolRuntime.execute(anyString(), any(), anyLong(), anyInt(), any()))
            .thenReturn(ToolExecutionResult.success(call.id(), call.name(), ToolResultStatus.SUCCESS,
                "任务结果已接受", new ObjectMapper().createObjectNode()
                    .put("accepted", true).put("outcome", "UNABLE_TO_CONFIRM"), 1));
        when(llm.stream(anyString(), anyInt(), any(LlmRequest.class))).thenReturn(
            Flux.just(LlmChunk.completed(List.of(call))), Flux.just(LlmChunk.text("已记录。"),
                LlmChunk.completed(List.of())));

        List<AgentTaskEvent> events = new ArrayList<>();
        agentLoop.runMainLoop(problemContext("请判断是否能解决"), events::add);

        assertThat(events.get(events.size() - 1).getType()).isEqualTo(AgentTaskEventType.TASK_COMPLETED);
        verify(toolRuntime).execute(anyString(), any(), anyLong(), anyInt(), any());
    }

    @Test
    void shouldCompleteInOneModelRoundWhenOutcomeContainsAnswer() {
        // 1、模型调用结束工具并携带回答；2、Harness 接受结构化结果；
        // 3、直接发布完成事件。
        ToolCall call = new ToolCall("call-outcome-answer", "function", "submitTaskOutcome",
            "{\"outcome\":\"UNABLE_TO_CONFIRM\",\"reason\":\"信息不足\","
                + "\"answer\":\"当前证据不足，暂时无法确认根因。\"}");
        ToolDefinition definition = new ToolDefinition("submitTaskOutcome", "提交任务结果", "{}");
        when(toolRuntime.listInternalTools()).thenReturn(List.of(definition));
        when(toolRuntime.isInternalTool("submitTaskOutcome")).thenReturn(true);
        when(toolRuntime.prepareExecutions(any())).thenReturn(List.of(
            PreparedToolExecution.executable(call, noOpTarget(), call.arguments(), "internal")));
        when(toolRuntime.execute(anyString(), any(), anyLong(), anyInt(), any()))
            .thenReturn(ToolExecutionResult.success(call.id(), call.name(), ToolResultStatus.SUCCESS,
                "任务结果已接受", new ObjectMapper().createObjectNode()
                    .put("accepted", true).put("outcome", "UNABLE_TO_CONFIRM")
                    .put("answer", "当前证据不足，暂时无法确认根因。"), 1));
        when(llm.stream(anyString(), anyInt(), any(LlmRequest.class)))
            .thenReturn(Flux.just(LlmChunk.completed(List.of(call))));

        List<AgentTaskEvent> events = new ArrayList<>();
        agentLoop.runMainLoop(problemContext("请判断是否能解决"), events::add);

        assertThat(events.get(events.size() - 1).getType()).isEqualTo(AgentTaskEventType.TASK_COMPLETED);
        assertThat(events.get(events.size() - 1).getAnswer())
            .isEqualTo("当前证据不足，暂时无法确认根因。");
        verify(llm).stream(anyString(), anyInt(), any(LlmRequest.class));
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
            "{\"outcome\":\"UNABLE_TO_CONFIRM\",\"reason\":\"信息不足\"}");
        ToolDefinition definition = new ToolDefinition("submitTaskOutcome", "提交任务结果", "{}");
        when(toolRuntime.listInternalTools()).thenReturn(List.of(definition));
        when(toolRuntime.isInternalTool("submitTaskOutcome")).thenReturn(true);
        when(toolRuntime.prepareExecutions(any())).thenReturn(List.of(
            PreparedToolExecution.executable(call, noOpTarget(), call.arguments(), "internal")));
        when(toolRuntime.execute(anyString(), any(), anyLong(), anyInt(), any()))
            .thenReturn(ToolExecutionResult.success(call.id(), call.name(), ToolResultStatus.SUCCESS,
                "任务结果已接受", new ObjectMapper().createObjectNode()
                    .put("accepted", true).put("outcome", "UNABLE_TO_CONFIRM"), 1));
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

    @Test
    void shouldRenderStructuredFailureAnswerWhenTaskOutcomeRetriesExhausted() {
        // 1、模型连续输出普通文本；2、Harness 重试两次；3、失败事件携带固定回答。
        when(finalReasonGateService.hasAcceptedFinalReason("task-problem")).thenReturn(false);
        when(llm.stream(anyString(), anyInt(), any(LlmRequest.class))).thenReturn(
            Flux.just(LlmChunk.text("无法确认原因"), LlmChunk.completed(List.of())));

        List<AgentTaskEvent> events = agentLoop.startAgentLoopReactive(
            problemContext("请判断是否能解决")).collectList().block(Duration.ofSeconds(5));

        assertThat(events).isNotNull();
        AgentTaskEvent failed = events.get(events.size() - 1);
        assertThat(failed.getType()).isEqualTo(AgentTaskEventType.TASK_FAILED);
        assertThat(failed.getErrorCode()).isEqualTo("AGENT_MODEL_PROTOCOL_FAILURE");
        assertThat(failed.getAnswer()).contains("### 排查结论", "### 核验依据", "### 建议与下一步");
        assertThat(failed.getAnswer()).contains("不是用户排查信息不足");
    }

    private AgentLoopService createAgentLoop(ToolExecutionProperties executionProperties) {
        return new AgentLoopService(llm, toolRuntime, toolCallProperties, executionProperties,
            toolExecutionScheduler, agentExecutionScheduler, lifecycleService, evidenceRegistrationService,
            finalReasonGateService, new ToolResultFormatter(new ObjectMapper()),
            new ToolBatchDependencyPlanner(), new TaskFailureAnswerService());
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
