package com.aiagent.agent.core;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.properties.AppProperties.AgentTaskProperties;
import com.aiagent.agent.config.properties.AppProperties.AgentLoopProperties;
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
import com.aiagent.agent.observability.management.ToolObservationRecorder;
import com.aiagent.agent.observability.management.RuntimeObservationRecorder;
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
import com.aiagent.agent.tool.model.ToolErrorType;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.model.ToolCallValidationResult;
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
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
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
        assertThat(events.subList(1, 3)).allMatch(event -> Boolean.TRUE.equals(event.getChatResponse()));
        assertThat(events.get(3).getAnswer()).isEqualTo("你好，我可以帮你排查问题。");
        assertThat(events.get(3).getChatResponse()).isTrue();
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
        when(toolRuntime.prepareExecutions(any(), any())).thenReturn(List.of(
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
        assertThat(events.stream().filter(event -> event.getType() == AgentTaskEventType.CONTENT_DELTA))
            .allMatch(event -> Boolean.TRUE.equals(event.getChatResponse()));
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
        assertThat(events.stream().filter(event -> event.getType() == AgentTaskEventType.CONTENT_DELTA))
            .allMatch(event -> !Boolean.TRUE.equals(event.getChatResponse()));
        assertThat(events.get(events.size() - 1).getAnswer()).isEqualTo(expectedAnswer);
    }

    @Test
    void shouldCompleteToolRoundBeforeCallingModelAgain() {
        // 1、模型调用工具；2、等待工具完成；3、模型生成回答。
        ToolCall call = new ToolCall("call-1", "function", "service_status", "{}");
        ToolDefinition definition = new ToolDefinition("service_status", "查询服务状态", "{\"type\":\"object\"}");
        when(toolRuntime.listExternalTools()).thenReturn(List.of(definition));
        when(toolRuntime.prepareExecutions(any(), any())).thenReturn(List.of(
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
        verify(toolRuntime).prepareExecutions(any(), any());
        verify(toolRuntime).execute(anyString(), any(), anyLong(), anyInt(), any());
    }

    @Test
    void shouldPersistObservedPlanBeforeExecutionAndAppendBeforeNextModel() {
        ToolObservationRecorder tools = org.mockito.Mockito.mock(ToolObservationRecorder.class);
        RuntimeObservationRecorder legacy = org.mockito.Mockito.mock(RuntimeObservationRecorder.class);
        agentLoop.setToolObservationRecorder(tools);
        agentLoop.setObservationRecorder(legacy);
        ToolCall call = new ToolCall("observed-call", "function", "service_status", "{}");
        when(toolRuntime.listExternalTools()).thenReturn(List.of(new ToolDefinition("service_status", "状态", "{}")));
        when(toolRuntime.prepareExecutions(any(), any())).thenReturn(List.of(
            PreparedToolExecution.executable(call, noOpTarget(), "{}", "schema-hash")));
        when(toolRuntime.execute(anyString(), any(), anyLong(), anyInt(), any()))
            .thenReturn(ToolExecutionResult.success(call.id(), call.name(), ToolResultStatus.SUCCESS,
                "已完成", new ObjectMapper().createObjectNode(), 1));
        when(llm.stream(anyString(), anyInt(), any())).thenAnswer(invocation -> {
            if (invocation.getArgument(1, Integer.class) == 1) {
                return Flux.just(LlmChunk.completed(List.of(call)));
            }
            verify(tools).appended("task-knowledge", 1);
            return Flux.just(LlmChunk.text("已确认"), LlmChunk.completed(List.of()));
        });
        agentLoop.runMainLoop(knowledgeContext("检查"), event -> { });
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(lifecycleService, toolRuntime, tools);
        order.verify(lifecycleService).createPendingExecutionsWithBatch(eq("task-knowledge"), isNull(),
            eq(0L), eq(1), any(java.time.Instant.class), anyList());
        order.verify(toolRuntime).execute(anyString(), any(), anyLong(), anyInt(), any());
        order.verify(tools).appended("task-knowledge", 1);
        verify(tools).queued(eq("task-knowledge"), eq("observed-call"), anyLong());
        verify(legacy, never()).batch(anyString(), anyInt(), anyInt(), any(), anyLong(),
            org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void shouldPersistActualToolDuration() {
        // 1、让工具产生可观测耗时；2、完成一轮工具调用；3、验证生命周期结果保存了实际耗时。
        ToolCall call = new ToolCall("call-duration", "function", "service_status", "{}");
        when(toolRuntime.listExternalTools()).thenReturn(List.of(
            new ToolDefinition("service_status", "查询服务状态", "{\"type\":\"object\"}")));
        when(toolRuntime.prepareExecutions(any(), any())).thenReturn(List.of(
            PreparedToolExecution.executable(call, noOpTarget(), "{}", "schema-hash")));
        when(toolRuntime.execute(anyString(), any(), anyLong(), anyInt(), any())).thenAnswer(invocation -> {
            Thread.sleep(10);
            return ToolExecutionResult.success(call.id(), call.name(), ToolResultStatus.SUCCESS,
                "工具执行成功", new ObjectMapper().createObjectNode().put("status", "UP"), 1);
        });
        when(llm.stream(anyString(), anyInt(), any(LlmRequest.class))).thenReturn(
            Flux.just(LlmChunk.completed(List.of(call))),
            Flux.just(LlmChunk.text("服务当前正常。"), LlmChunk.completed(List.of())));

        agentLoop.runMainLoop(knowledgeContext("检查服务状态"), event -> { });

        ArgumentCaptor<ToolExecutionResult> resultCaptor = ArgumentCaptor.forClass(ToolExecutionResult.class);
        verify(lifecycleService).completeExecutionAndGetSnapshotKey(
            anyString(), isNull(), anyLong(), resultCaptor.capture());
        assertThat(resultCaptor.getValue().getDurationMillis()).isGreaterThanOrEqualTo(10);
    }

    /** 权限拒绝与成功调用一起进入屏障，下一轮模型必须看到完整且关联正确的结果。 */
    @Test
    void shouldCompleteMixedPermissionBatchBeforeNextModelRound() {
        UserRequestContext user = new UserRequestContext("tenant", "alice");
        ToolCall denied = new ToolCall("denied", "function", "query_log", "{\"app_id\":\"secret\"}");
        ToolCall allowed = new ToolCall("allowed", "function", "query_moni", "{\"app_id\":\"order\"}");
        when(toolRuntime.listExternalTools()).thenReturn(List.of(
            new ToolDefinition("query_log", "日志", "{}"), new ToolDefinition("query_moni", "监控", "{}")));
        when(toolRuntime.prepareExecutions(any(), any())).thenReturn(List.of(
            PreparedToolExecution.rejected(denied, ToolErrorType.PERMISSION_DENIED),
            PreparedToolExecution.executable(allowed, noOpTarget(), allowed.arguments(), "hash")));
        AtomicInteger completed = new AtomicInteger();
        when(toolRuntime.execute(anyString(), any(), anyLong(), anyInt(), any())).thenAnswer(invocation -> {
            PreparedToolExecution execution = invocation.getArgument(4);
            assertThat(execution.toolCall().id()).isEqualTo("allowed");
            completed.incrementAndGet();
            return ToolExecutionResult.success(allowed.id(), allowed.name(), ToolResultStatus.SUCCESS,
                "查询成功", new ObjectMapper().createObjectNode().put("healthy", true), 1);
        });
        AtomicInteger rounds = new AtomicInteger();
        when(llm.stream(anyString(), anyInt(), any(LlmRequest.class))).thenAnswer(invocation -> {
            if (rounds.getAndIncrement() == 0) {
                return Flux.just(LlmChunk.completed(List.of(denied, allowed)));
            }
            assertThat(completed.get()).isEqualTo(1);
            LlmRequest request = invocation.getArgument(2);
            assertThat(request.messages().stream().flatMap(message -> message.toolResults().stream()).toList())
                .extracting(com.aiagent.agent.tool.model.ToolResult::toolCallId).containsExactly("denied", "allowed");
            return Flux.just(LlmChunk.text("监控正常，日志没有权限。"), LlmChunk.completed(List.of()));
        });
        List<AgentTaskEvent> events = new ArrayList<>();
        agentLoop.runMainLoop(knowledgeContext("检查服务"), user, events::add, () -> false);
        verify(toolRuntime).prepareExecutions(org.mockito.ArgumentMatchers.eq(user), any());
        assertThat(rounds.get()).isEqualTo(2);
        assertThat(events.stream().filter(event -> event.getType() == AgentTaskEventType.TOOL_CALL_COMPLETED
            && "denied".equals(event.getToolCallId())).toList()).singleElement()
            .satisfies(event -> assertThat(event.getSummary()).isEqualTo("无权限，查询未执行"));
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
        when(toolRuntime.prepareExecutions(any(), any())).thenReturn(List.of(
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
        when(toolRuntime.prepareExecutions(any(), any())).thenReturn(List.of(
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

    /** 所有本次查询被拒绝后，模型可通过真实结束工具正常提交无法确认，而不是报任务执行失败。 */
    @Test
    void shouldFinishUnableToConfirmAfterAllQueriesDenied() {
        assertPermissionLimitedOutcome(false);
    }

    /** 一项查询成功仍可能缺少关键证据，正常保留已有结果并提交无法确认。 */
    @Test
    void shouldFinishUnableToConfirmWithPartialEvidence() {
        assertPermissionLimitedOutcome(true);
    }

    /** 1、生成权限受限批次；2、回填完整结果；3、执行真实结束工具；4、核验最终状态与用户回答。 */
    private void assertPermissionLimitedOutcome(boolean includeMetric) {
        ToolCall denied = new ToolCall("denied", "function", "query_log", "{\"app_id\":\"order\"}");
        ToolCall metric = new ToolCall("metric", "function", "query_moni", "{\"app_id\":\"order\"}");
        ToolCall terminal = new ToolCall("end", "function", "submitTaskOutcome",
            "{\"outcome\":\"UNABLE_TO_CONFIRM\",\"reason\":\"缺少日志证据\","
                + "\"answer\":\"缺少日志查询权限，现有证据不足以确认根因，请申请相关权限后继续排查。\"}");
        List<PreparedToolExecution> plans = new ArrayList<>();
        plans.add(PreparedToolExecution.rejected(denied, ToolErrorType.PERMISSION_DENIED));
        if (includeMetric) {
            plans.add(PreparedToolExecution.executable(metric, noOpTarget(), metric.arguments(), "schema"));
        }
        when(toolRuntime.listExternalTools()).thenReturn(List.of(
            new ToolDefinition("query_log", "日志", "{}"), new ToolDefinition("query_moni", "指标", "{}")));
        when(toolRuntime.listInternalTools()).thenReturn(List.of(
            new ToolDefinition("submitTaskOutcome", "提交结果", "{}")));
        when(toolRuntime.isInternalTool("submitTaskOutcome")).thenReturn(true);
        when(toolRuntime.prepareExecutions(any(), any())).thenReturn(plans,
            List.of(PreparedToolExecution.internal(terminal, terminal.arguments())));
        var provider = new com.aiagent.agent.tool.internal.AgentControlToolProvider(
            org.mockito.Mockito.mock(com.aiagent.agent.problem.service.EvidenceLoopService.class), new ObjectMapper());
        when(toolRuntime.execute(anyString(), any(), anyLong(), anyInt(), any())).thenAnswer(invocation -> {
            PreparedToolExecution execution = invocation.getArgument(4);
            assertThat(execution.toolCall().id()).isNotEqualTo("denied");
            return execution.toolCall().id().equals("end")
                ? provider.runTool("task-problem", "executor", 1, 2, execution)
                : ToolExecutionResult.success(metric.id(), metric.name(), ToolResultStatus.SUCCESS,
                    "查询完成", new ObjectMapper().createObjectNode().put("errorCount", 5), 1);
        });
        when(llm.stream(anyString(), anyInt(), any(LlmRequest.class))).thenReturn(
            Flux.just(LlmChunk.completed(includeMetric ? List.of(denied, metric) : List.of(denied))),
            Flux.just(LlmChunk.completed(List.of(terminal))));
        List<AgentTaskEvent> events = new ArrayList<>();
        agentLoop.runMainLoop(problemContext("排查订单异常"), events::add);
        AgentTaskEvent completed = events.get(events.size() - 1);
        assertThat(completed.getType()).isEqualTo(AgentTaskEventType.TASK_COMPLETED);
        assertThat(completed.getOutcome()).isEqualTo(TaskOutcome.UNABLE_TO_CONFIRM);
        assertThat(completed.getAnswer()).contains("缺少日志查询权限", "证据不足以确认根因");
        verify(toolRuntime, org.mockito.Mockito.times(includeMetric ? 2 : 1))
            .execute(anyString(), any(), anyLong(), anyInt(), any());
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
        when(toolRuntime.prepareExecutions(any(), any())).thenReturn(List.of(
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
    void shouldCompleteUnableToConfirmWhenTaskOutcomeRetriesExhausted() {
        // 1、模型连续输出普通文本；2、Harness 重试两次；3、正常收口为无法确认。
        when(finalReasonGateService.hasAcceptedFinalReason("task-problem")).thenReturn(false);
        when(llm.stream(anyString(), anyInt(), any(LlmRequest.class))).thenReturn(
            Flux.just(LlmChunk.text("无法确认原因"), LlmChunk.completed(List.of())));

        List<AgentTaskEvent> events = agentLoop.startAgentLoopReactive(
            problemContext("请判断是否能解决")).collectList().block(Duration.ofSeconds(5));

        assertThat(events).isNotNull();
        AgentTaskEvent completed = events.get(events.size() - 1);
        assertThat(completed.getType()).isEqualTo(AgentTaskEventType.TASK_COMPLETED);
        assertThat(completed.getOutcome()).isEqualTo(TaskOutcome.UNABLE_TO_CONFIRM);
        assertThat(completed.getAnswer()).contains("### 排查结论", "### 核验依据", "### 建议与下一步");
        assertThat(completed.getAnswer()).contains("多次未能正确提交任务结果");
    }

    @Test
    void shouldCompleteUnableToConfirmWhenTerminalToolRetriesExhausted() {
        // 1、模型连续提交未通过门禁的结束工具；2、Harness 允许两次纠错；
        // 3、第三次仍失败时正常收口。
        ToolDefinition definition = new ToolDefinition("recordFinalReason", "记录最终原因", "{}");
        when(finalReasonGateService.hasAcceptedFinalReason("task-problem")).thenReturn(false);
        when(toolRuntime.listInternalTools()).thenReturn(List.of(definition));
        when(toolRuntime.listTerminalTools()).thenReturn(List.of(definition));
        when(toolRuntime.isInternalTool("recordFinalReason")).thenReturn(true);
        when(toolRuntime.prepareExecutions(any(), any())).thenAnswer(invocation -> {
            List<ToolCallValidationResult> decisions = invocation.getArgument(1);
            return decisions.stream().map(decision -> PreparedToolExecution.internal(
                decision.toolCall(), decision.toolCall().arguments())).toList();
        });
        when(toolRuntime.execute(anyString(), anyString(), anyLong(), anyInt(), any()))
            .thenAnswer(invocation -> {
                PreparedToolExecution execution = invocation.getArgument(4);
                ToolCall call = execution.toolCall();
                return ToolExecutionResult.remoteFailure(call.id(), call.name(), ToolResultStatus.REJECTED,
                    "证据门禁未通过", ToolErrorType.INVALID_ARGUMENTS, 1);
            });
        when(llm.stream(anyString(), anyInt(), any(LlmRequest.class))).thenReturn(
            terminalToolCall("terminal-1"), terminalToolCall("terminal-2"), terminalToolCall("terminal-3"));

        List<AgentTaskEvent> events = new ArrayList<>();
        agentLoop.runMainLoop(problemContext("请确认根因"), events::add);

        AgentTaskEvent completed = events.get(events.size() - 1);
        assertThat(completed.getType()).isEqualTo(AgentTaskEventType.TASK_COMPLETED);
        assertThat(completed.getOutcome()).isEqualTo(TaskOutcome.UNABLE_TO_CONFIRM);
        verify(llm, org.mockito.Mockito.times(3)).stream(anyString(), anyInt(), any(LlmRequest.class));
    }

    @Test
    void shouldReserveLastModelRoundForFinalAnswer() {
        // 1、把排查预算设为两轮；2、首轮执行查询工具；3、最后一轮关闭工具并生成回答。
        AgentLoopProperties loopProperties = new AgentLoopProperties();
        loopProperties.setProblemMaxModelRounds(2);
        when(finalReasonGateService.hasAcceptedFinalReason("task-problem")).thenReturn(false);
        agentLoop = createAgentLoop(new ToolExecutionProperties(), loopProperties);
        ToolCall call = new ToolCall("call-budget", "function", "service_status", "{}");
        when(toolRuntime.listExternalTools()).thenReturn(List.of(
            new ToolDefinition("service_status", "查询服务状态", "{}")));
        when(toolRuntime.prepareExecutions(any(), any())).thenReturn(List.of(
            PreparedToolExecution.executable(call, noOpTarget(), "{}", "schema-hash")));
        when(toolRuntime.execute(anyString(), anyString(), anyLong(), anyInt(), any()))
            .thenReturn(ToolExecutionResult.success(call.id(), call.name(), ToolResultStatus.SUCCESS,
                "查询完成", new ObjectMapper().createObjectNode().put("status", "UP"), 1));
        when(llm.stream(anyString(), anyInt(), any(LlmRequest.class))).thenReturn(
            Flux.just(LlmChunk.completed(List.of(call))),
            Flux.just(LlmChunk.text("现有证据不足，暂时无法确认根因。"), LlmChunk.completed(List.of())));

        List<AgentTaskEvent> events = new ArrayList<>();
        agentLoop.runMainLoop(problemContext("检查服务状态"), events::add);

        AgentTaskEvent completed = events.get(events.size() - 1);
        assertThat(completed.getOutcome()).isEqualTo(TaskOutcome.UNABLE_TO_CONFIRM);
        ArgumentCaptor<LlmRequest> requestCaptor = ArgumentCaptor.forClass(LlmRequest.class);
        verify(llm, org.mockito.Mockito.times(2)).stream(anyString(), anyInt(), requestCaptor.capture());
        assertThat(requestCaptor.getAllValues().get(1).tools()).isEmpty();
    }

    @Test
    void shouldShowReservedFinalAnswerBeforeModelStreamCompletes() {
        // 1、首轮进入工具阶段；2、最后一轮首块到达时立即发布；3、保留独立空格块且不重复发送全文。
        AgentLoopProperties loopProperties = new AgentLoopProperties();
        loopProperties.setProblemMaxModelRounds(2);
        agentLoop = createAgentLoop(new ToolExecutionProperties(), loopProperties);
        ToolCall call = new ToolCall("call-stream-final", "function", "service_status", "{}");
        when(toolRuntime.listExternalTools()).thenReturn(List.of(
            new ToolDefinition("service_status", "查询服务状态", "{}")));
        when(toolRuntime.prepareExecutions(any(), any())).thenReturn(List.of(
            PreparedToolExecution.executable(call, noOpTarget(), "{}", "schema-hash")));
        when(toolRuntime.execute(anyString(), anyString(), anyLong(), anyInt(), any()))
            .thenReturn(ToolExecutionResult.success(call.id(), call.name(), ToolResultStatus.SUCCESS,
                "查询完成", new ObjectMapper().createObjectNode().put("status", "UP"), 1));
        List<AgentTaskEvent> events = new ArrayList<>();
        Flux<LlmChunk> finalRound = Flux.concat(Flux.just(LlmChunk.text("第一段")), Flux.defer(() -> {
            assertThat(events.stream().filter(event -> event.getType() == AgentTaskEventType.CONTENT_DELTA)
                .map(AgentTaskEvent::getContent).toList()).containsExactly("第一段");
            return Flux.just(LlmChunk.text(" "), LlmChunk.text("第二段"), LlmChunk.completed(List.of()));
        }));
        when(llm.stream(anyString(), anyInt(), any(LlmRequest.class))).thenReturn(
            Flux.just(LlmChunk.completed(List.of(call))), finalRound);

        agentLoop.runMainLoop(problemContext("检查服务状态"), events::add);

        assertThat(events.stream().filter(event -> event.getType() == AgentTaskEventType.CONTENT_DELTA)
            .map(AgentTaskEvent::getContent).toList()).containsExactly("第一段", " ", "第二段");
        assertThat(events.get(events.size() - 1).getAnswer()).isEqualTo("第一段 第二段");
    }

    @Test
    void shouldCompleteUnableToConfirmWhenModelDurationBudgetExpires() {
        // 1、设置很短的累计模型预算；2、模拟模型流不结束；3、预算超时后由 Harness 正常收口。
        AgentLoopProperties loopProperties = new AgentLoopProperties();
        loopProperties.setProblemMaxModelDuration(Duration.ofMillis(80));
        loopProperties.setProblemFinalAnswerReserve(Duration.ofMillis(20));
        when(finalReasonGateService.hasAcceptedFinalReason("task-problem")).thenReturn(false);
        agentLoop = createAgentLoop(new ToolExecutionProperties(), loopProperties);
        when(llm.stream(anyString(), anyInt(), any(LlmRequest.class))).thenReturn(Flux.never());

        List<AgentTaskEvent> events = new ArrayList<>();
        agentLoop.runMainLoop(problemContext("检查服务状态"), events::add);

        AgentTaskEvent completed = events.get(events.size() - 1);
        assertThat(completed.getType()).isEqualTo(AgentTaskEventType.TASK_COMPLETED);
        assertThat(completed.getOutcome()).isEqualTo(TaskOutcome.UNABLE_TO_CONFIRM);
        assertThat(completed.getAnswer()).contains("模型累计耗时已达到任务预算");
    }

    /** 创建一次未携带有效证据的结束工具调用响应。 */
    private Flux<LlmChunk> terminalToolCall(String callId) {
        ToolCall call = new ToolCall(callId, "function", "recordFinalReason", "{}");
        return Flux.just(LlmChunk.completed(List.of(call)));
    }

    private AgentLoopService createAgentLoop(ToolExecutionProperties executionProperties) {
        return new AgentLoopService(llm, toolRuntime, toolCallProperties, executionProperties,
            toolExecutionScheduler, agentExecutionScheduler, lifecycleService, evidenceRegistrationService,
            finalReasonGateService, new ToolResultFormatter(new ObjectMapper()),
            new ToolBatchDependencyPlanner(), new TaskFailureAnswerService());
    }

    /** 使用指定主循环预算创建测试服务。 */
    private AgentLoopService createAgentLoop(ToolExecutionProperties executionProperties,
        AgentLoopProperties loopProperties) {
        return new AgentLoopService(llm, toolRuntime, toolCallProperties, loopProperties, executionProperties,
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
