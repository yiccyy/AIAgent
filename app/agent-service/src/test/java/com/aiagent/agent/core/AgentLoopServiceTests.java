package com.aiagent.agent.core;

import com.aiagent.agent.config.properties.AppProperties.AgentTaskProperties;
import com.aiagent.agent.config.properties.AppProperties.ToolExecutionProperties;
import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.client.ChatModelClient;
import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.common.exception.AgentErrorCode;
import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.config.task.AgentExecutionScheduler;
import com.aiagent.agent.config.tool.ToolExecutionScheduler;
import com.aiagent.agent.conversation.enums.ConversationMode;
import com.aiagent.agent.problem.service.EvidenceRegistrationService;
import com.aiagent.agent.problem.service.FinalReasonGateService;
import com.aiagent.agent.task.enums.TaskOutcome;
import com.aiagent.agent.task.event.AgentTaskEvent;
import com.aiagent.agent.task.event.AgentTaskEventType;
import com.aiagent.agent.task.service.ToolExecutionLifecycleService;
import com.aiagent.agent.tool.constant.ToolResultDescriptionConstants;
import com.aiagent.agent.tool.internal.AgentControlToolProvider;
import com.aiagent.agent.tool.mcp.service.McpToolService;
import com.aiagent.agent.tool.model.PreparedToolExecution;
import com.aiagent.agent.tool.model.ToolCallLimitTracker;
import com.aiagent.agent.tool.model.ToolCallValidationResult;
import com.aiagent.agent.tool.model.ToolErrorType;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.model.ToolResultStatus;
import com.aiagent.agent.tool.service.ToolCallComparisonKeyGenerator;
import com.aiagent.agent.tool.service.ToolResultFormatter;
import com.aiagent.agent.tool.service.ToolBatchDependencyPlanner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import tools.jackson.databind.ObjectMapper;

/**
 * 验证 AgentLoopService 中查询型工具调用限制和真实模型执行流程。
 */
@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
@SuppressWarnings("unchecked")
class AgentLoopServiceTests {

    @Mock
    private ChatModelClient chatModelClient;

    @Mock
    private McpToolService mcpToolClient;

    @Mock
    private ToolExecutionLifecycleService toolExecutionLifecycleService;

    @Mock
    private EvidenceRegistrationService evidenceRegistrationService;

    @Mock
    private AgentControlToolProvider agentControlToolProvider;

    @Mock
    private FinalReasonGateService finalReasonGateService;

    private ToolCallProperties toolCallProperties;
    private ToolExecutionProperties toolExecutionProperties;
    private ToolExecutionScheduler toolExecutionScheduler;
    private AgentExecutionScheduler agentExecutionScheduler;
    private ToolCallComparisonKeyGenerator comparisonKeyGenerator;
    private ToolResultFormatter toolResultFormatter;
    private AgentLoopService executionService;

    @BeforeEach
    void setUp() {
        // 1. 创建工具、提示词和 JSON 组件；2. 组装待测试的 AgentLoopService。
        toolCallProperties = new ToolCallProperties();
        toolCallProperties.setRetryInterval(Duration.ZERO);
        toolExecutionProperties = new ToolExecutionProperties();
        toolExecutionScheduler = new ToolExecutionScheduler(
            toolExecutionProperties, new SimpleMeterRegistry());
        agentExecutionScheduler = new AgentExecutionScheduler(new AgentTaskProperties(), new SimpleMeterRegistry());
        ObjectMapper objectMapper = new ObjectMapper();
        comparisonKeyGenerator = new ToolCallComparisonKeyGenerator(objectMapper);
        toolResultFormatter = new ToolResultFormatter(objectMapper);
        org.mockito.Mockito.lenient().when(toolExecutionLifecycleService.createPendingExecutions(
            anyString(), anyList())).thenReturn(Mono.empty());
        org.mockito.Mockito.lenient().when(toolExecutionLifecycleService.markRunning(
            anyString(), anyString())).thenReturn(Mono.empty());
        org.mockito.Mockito.lenient().when(toolExecutionLifecycleService.completeExecution(
            anyString(), any())).thenReturn(Mono.empty());
        org.mockito.Mockito.lenient().when(evidenceRegistrationService.registerSuccessfulEvidence(
            anyString(), any())).thenReturn(Mono.just(List.of()));
        org.mockito.Mockito.lenient().when(evidenceRegistrationService.registerSuccessfulEvidenceSync(
            anyString(), anyString(), any(Long.class), any())).thenReturn(List.of());
        org.mockito.Mockito.lenient().when(agentControlToolProvider.getTools()).thenReturn(List.of());
        org.mockito.Mockito.lenient().when(agentControlToolProvider.isInternalTool(anyString())).thenReturn(false);
        org.mockito.Mockito.lenient().when(finalReasonGateService.hasAcceptedFinalReason(anyString()))
            .thenReturn(Mono.just(true));
        org.mockito.Mockito.lenient().when(finalReasonGateService.hasAcceptedFinalReasonSync(anyString()))
            .thenReturn(true);
        org.mockito.Mockito.lenient().when(mcpToolClient.listAvailableToolsSync()).thenAnswer(invocation -> {
            return mcpToolClient.getAvailableTools().block();
        });
        org.mockito.Mockito.lenient().when(chatModelClient.callModelResponse(
            anyString(), anyInt(), anyList(), anyList())).thenAnswer(invocation -> {
            List<ChatResponse> responses = chatModelClient.streamModelResponse(
                invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2),
                invocation.getArgument(3)).collectList().block();
            return responses == null || responses.isEmpty() ? null : responses.get(responses.size() - 1);
        });
        org.mockito.Mockito.lenient().when(mcpToolClient.prepareExecutions(anyList(), anyList()))
            .thenAnswer(invocation -> prepareTestExecutions(invocation.getArgument(0)));
        executionService = new AgentLoopService(chatModelClient, mcpToolClient, toolCallProperties,
            toolExecutionProperties, toolExecutionScheduler, agentExecutionScheduler, toolExecutionLifecycleService,
            evidenceRegistrationService, agentControlToolProvider, finalReasonGateService, toolResultFormatter,
            new ToolBatchDependencyPlanner());
    }

    @AfterEach
    void tearDown() {
        // 1、等待测试中的工具任务结束；2、关闭专用调度器，避免测试线程泄漏。
        toolExecutionScheduler.close();
        agentExecutionScheduler.close();
    }

    @Test
    void shouldForwardNativeModelChunksWithoutExecutingTool(CapturedOutput output) {
        // 1. 模拟两个原生模型响应块；2. 执行流式 Agent；3. 验证没有执行工具。
        when(mcpToolClient.getAvailableTools()).thenReturn(Mono.just(List.of()));
        when(chatModelClient.streamModelResponse(anyString(), anyInt(), anyList(), anyList()))
            .thenAnswer(invocation -> {
                List<Message> messages = invocation.getArgument(2);
                assertThat(messages.get(0).getMessageType()).isEqualTo(MessageType.SYSTEM);
                return Flux.just(textResponse("请先检查"), textResponse("服务健康状态。"));
            });

        List<AgentTaskEvent> events = collectEvents(executionService.startAgentLoop(
            resolvedContext("服务为什么不可用？")));

        assertThat(events).extracting(AgentTaskEvent::getType).containsExactly(
            AgentTaskEventType.TASK_STARTED,
            AgentTaskEventType.CONTENT_DELTA,
            AgentTaskEventType.CONTENT_DELTA,
            AgentTaskEventType.TASK_COMPLETED);
        assertThat(events.get(3).getAnswer()).isEqualTo("请先检查服务健康状态。");
        assertThat(events.get(0).getConversationId()).isEqualTo("conversation-test");
        assertThat(events.get(0).getUserMessageId()).isEqualTo(1L);
        assertThat(events.get(0).getAssistantMessageId()).isEqualTo(2L);
        assertThat(output).contains("Agent 接口首字耗时，taskId=").contains("elapsedMs=");
        verify(mcpToolClient, never()).executeTool(anyString(), any());
    }

    @Test
    void shouldCompleteKnowledgeAnswerWithoutProblemGateOrControlTools() {
        // 1、准备知识答疑模式；2、验证不加载排障控制工具；
        // 3、验证回答不经过最终原因门禁。
        AtomicReference<List<ToolCallback>> receivedTools = new AtomicReference<>();
        when(mcpToolClient.getAvailableTools()).thenReturn(Mono.just(List.of()));
        when(chatModelClient.streamModelResponse(anyString(), anyInt(), anyList(), anyList()))
            .thenAnswer(invocation -> {
                receivedTools.set(invocation.getArgument(3));
                return Flux.just(textResponse("知识库回答"));
            });

        List<AgentTaskEvent> events = collectEvents(executionService.startAgentLoop(
            knowledgeContext("什么是服务熔断？")));

        assertThat(receivedTools.get()).isEmpty();
        assertThat(events).extracting(AgentTaskEvent::getType).containsExactly(
            AgentTaskEventType.TASK_STARTED,
            AgentTaskEventType.CONTENT_DELTA,
            AgentTaskEventType.TASK_COMPLETED);
        assertThat(events.get(0).getStage()).isEqualTo("正在理解问题");
        assertThat(events.get(1).getStage()).isEqualTo("正在生成回答");
        verify(agentControlToolProvider, never()).getTools();
        verify(finalReasonGateService, never()).hasAcceptedFinalReason(anyString());
    }

    @Test
    void shouldCompleteProblemCapabilityAnswerWithNoConclusionOutcome() {
        // 1、模型先提交 NO_CONCLUSION；2、Harness 接受结束许可；
        // 3、验证能力说明正常完成且不经过最终原因门禁。
        ToolCallback outcomeTool = org.mockito.Mockito.mock(ToolCallback.class);
        when(outcomeTool.getToolDefinition()).thenReturn(testToolDefinition(
            AgentControlToolProvider.SUBMIT_TASK_OUTCOME));
        when(agentControlToolProvider.getTools()).thenReturn(List.of(outcomeTool));
        when(agentControlToolProvider.isInternalTool(AgentControlToolProvider.SUBMIT_TASK_OUTCOME))
            .thenReturn(true);
        when(agentControlToolProvider.runToolSync(anyString(), any(), org.mockito.ArgumentMatchers.anyLong(),
            anyInt(), any())).thenAnswer(invocation -> acceptedOutcomeResult(
                invocation.getArgument(4), TaskOutcome.NO_CONCLUSION));
        when(mcpToolClient.getAvailableTools()).thenReturn(Mono.just(List.of()));
        when(chatModelClient.streamModelResponse(anyString(), anyInt(), anyList(), anyList()))
            .thenReturn(Flux.just(toolCallResponse("outcome-call",
                AgentControlToolProvider.SUBMIT_TASK_OUTCOME,
                "{\"outcome\":\"NO_CONCLUSION\",\"reason\":\"用户询问能力\"}")),
                Flux.just(textResponse("我可以使用只读工具协助排查线上问题。")));

        List<AgentTaskEvent> events = collectEvents(executionService.startAgentLoop(userContext("你会什么")));

        AgentTaskEvent completed = findEvent(events, AgentTaskEventType.TASK_COMPLETED);
        assertThat(completed.getOutcome()).isEqualTo(TaskOutcome.NO_CONCLUSION);
        assertThat(completed.getAnswer()).isEqualTo("我可以使用只读工具协助排查线上问题。");
        verify(finalReasonGateService, never()).hasAcceptedFinalReasonSync(anyString());
    }

    @Test
    void shouldHideServiceEntryToolInKnowledgeMode() {
        // 1、同时准备知识、排障、探活和时间工具；2、执行知识问答；
        // 3、验证模型只能看到知识检索工具。
        ToolCallback knowledgeTool = org.mockito.Mockito.mock(ToolCallback.class);
        when(knowledgeTool.getToolDefinition()).thenReturn(testToolDefinition("rag.search_knowledge"));
        ToolCallback serviceEntryTool = org.mockito.Mockito.mock(ToolCallback.class);
        when(serviceEntryTool.getToolDefinition()).thenReturn(testToolDefinition("findServiceEntry"));
        ToolCallback probeTool = org.mockito.Mockito.mock(ToolCallback.class);
        when(probeTool.getToolDefinition()).thenReturn(testToolDefinition("mcp_service_echo"));
        ToolCallback currentTimeTool = org.mockito.Mockito.mock(ToolCallback.class);
        when(currentTimeTool.getToolDefinition()).thenReturn(testToolDefinition("getCurrentTime"));
        ToolCallback timeRangeTool = org.mockito.Mockito.mock(ToolCallback.class);
        when(timeRangeTool.getToolDefinition()).thenReturn(testToolDefinition("calculateTimeRange"));
        when(mcpToolClient.getAvailableTools()).thenReturn(Mono.just(
            List.of(knowledgeTool, serviceEntryTool, probeTool, currentTimeTool, timeRangeTool)));
        AtomicReference<List<ToolCallback>> receivedTools = new AtomicReference<>();
        when(chatModelClient.streamModelResponse(anyString(), anyInt(), anyList(), anyList()))
            .thenAnswer(invocation -> {
                receivedTools.set(invocation.getArgument(3));
                return Flux.just(textResponse("知识库回答"));
            });

        collectEvents(executionService.startAgentLoop(knowledgeContext("什么是服务熔断？")));

        assertThat(receivedTools.get()).extracting(tool -> tool.getToolDefinition().name())
            .containsExactly("rag.search_knowledge");
        verify(agentControlToolProvider, never()).getTools();
    }

    @Test
    void shouldNotExposeTerminalToolsAfterKnowledgeCallLimitIsReached() {
        // 1、只允许一次知识检索；2、执行一次 RAG 工具；
        // 3、验证下一轮不再暴露任何内部结束工具。
        toolCallProperties.setMaxCallsPerTask(1);
        toolCallProperties.setMaxCallsPerModelResponse(1);
        toolCallProperties.setMaxRepeatedCalls(1);
        ToolCallback knowledgeTool = org.mockito.Mockito.mock(ToolCallback.class);
        when(knowledgeTool.getToolDefinition()).thenReturn(testToolDefinition("rag.search_knowledge"));
        when(mcpToolClient.getAvailableTools()).thenReturn(Mono.just(List.of(knowledgeTool)));
        mockSuccessfulToolExecution();

        List<List<ToolCallback>> receivedTools = new ArrayList<>();
        when(chatModelClient.streamModelResponse(anyString(), anyInt(), anyList(), anyList()))
            .thenAnswer(invocation -> {
                List<ToolCallback> tools = invocation.getArgument(3);
                receivedTools.add(tools);
                if (receivedTools.size() == 1) {
                    return Flux.just(toolCallResponse("call-knowledge", "rag.search_knowledge", "{}"));
                }
                List<Message> messages = invocation.getArgument(2);
                assertThat(tools).isEmpty();
                assertThat(messages.get(messages.size() - 1).getText())
                    .contains("知识检索次数已经达到上限");
                return Flux.just(textResponse("基于已经检索到的资料完成回答。"));
            });

        List<AgentTaskEvent> events = collectEvents(executionService.startAgentLoop(
            knowledgeContext("什么是服务熔断？")));

        assertThat(events.get(events.size() - 1).getType()).isEqualTo(AgentTaskEventType.TASK_COMPLETED);
        assertThat(receivedTools).hasSize(2);
        assertThat(receivedTools.get(0)).extracting(tool -> tool.getToolDefinition().name())
            .containsExactly("rag.search_knowledge");
        verify(agentControlToolProvider, never()).getTerminalTools();
    }

    @Test
    void shouldStreamToolEventsAndContinueModelStream() {
        // 1. 模拟模型请求工具；2. 执行同步 MCP 查询；3. 验证第二轮模型继续流式输出。
        ToolCallback mcpTool = org.mockito.Mockito.mock(ToolCallback.class);
        when(mcpTool.getToolDefinition()).thenReturn(testToolDefinition("service_status"));
        List<ToolCallback> currentMcpTools = List.of(mcpTool);
        when(mcpToolClient.getAvailableTools()).thenReturn(Mono.just(currentMcpTools));
        mockSuccessfulToolExecution();
        when(chatModelClient.streamModelResponse(anyString(), anyInt(), anyList(), anyList()))
            .thenReturn(Flux.just(toolCallResponse("call-1", "{}")),
                Flux.just(textResponse("服务当前处于 UP 状态。")));

        List<AgentTaskEvent> events = collectEvents(executionService.startAgentLoop(userContext("检查服务状态")));

        assertThat(events).extracting(AgentTaskEvent::getType).containsExactly(
            AgentTaskEventType.TASK_STARTED,
            AgentTaskEventType.STAGE_CHANGED,
            AgentTaskEventType.TOOL_CALL_STARTED,
            AgentTaskEventType.TOOL_CALL_COMPLETED,
            AgentTaskEventType.STAGE_CHANGED,
            AgentTaskEventType.CONTENT_DELTA,
            AgentTaskEventType.TASK_COMPLETED);
        assertThat(events.get(3).getSuccess()).isTrue();
        assertThat(events.get(1).getStage()).isEqualTo("正在执行排查工具");
        assertThat(events.get(4).getStage()).isEqualTo("正在验证排查结果");
        assertThat(events.get(6).getModelRequestCount()).isEqualTo(2);
        verify(chatModelClient, times(2)).streamModelResponse(
            anyString(), anyInt(), anyList(), anyList());
        verify(mcpToolClient).prepareExecutions(anyList(), anyList());
        verify(mcpToolClient).executeTool(anyString(), any());
    }

    @Test
    void shouldReloadToolSchemaBeforeNextModelRequest() {
        // 1、首轮使用旧工具定义；2、工具执行完成后返回新定义；
        // 3、验证同一任务的下一轮模型使用新 Schema。
        ToolCallback oldTool = org.mockito.Mockito.mock(ToolCallback.class);
        when(oldTool.getToolDefinition()).thenReturn(testToolDefinition(
            "service_status", "{\"type\":\"object\",\"properties\":{\"service\":{\"type\":\"string\"}}}"));
        ToolCallback newTool = org.mockito.Mockito.mock(ToolCallback.class);
        when(newTool.getToolDefinition()).thenReturn(testToolDefinition(
            "service_status", "{\"type\":\"object\",\"properties\":{\"serviceId\":{\"type\":\"string\"}}}"));
        when(mcpToolClient.getAvailableTools()).thenReturn(
            Mono.just(List.of(oldTool)), Mono.just(List.of(newTool)));
        mockSuccessfulToolExecution();
        List<List<ToolCallback>> receivedTools = new ArrayList<>();
        AtomicInteger modelCallNumber = new AtomicInteger();
        when(chatModelClient.streamModelResponse(anyString(), anyInt(), anyList(), anyList()))
            .thenAnswer(invocation -> {
                receivedTools.add(invocation.getArgument(3));
                return modelCallNumber.getAndIncrement() == 0
                    ? Flux.just(toolCallResponse("call-schema", "{}"))
                    : Flux.just(textResponse("服务当前处于 UP 状态。"));
            });

        List<AgentTaskEvent> events = collectEvents(executionService.startAgentLoop(userContext("检查服务状态")));

        assertThat(events.get(events.size() - 1).getType()).isEqualTo(AgentTaskEventType.TASK_COMPLETED);
        assertThat(receivedTools).hasSize(2);
        assertThat(receivedTools.get(0).get(0).getToolDefinition().inputSchema())
            .contains("service");
        assertThat(receivedTools.get(1).get(0).getToolDefinition().inputSchema())
            .contains("serviceId");
        verify(mcpToolClient, times(2)).getAvailableTools();
    }

    @Test
    void shouldFeedNormalizedToolExecutionFailureBackToModelWithoutSseDetails() {
        // 1. 模拟 MCP 工具失败；2. 将统一失败结果回填模型；3. 验证 SSE 只暴露成功标识。
        when(mcpToolClient.getAvailableTools()).thenReturn(Mono.just(List.of()));
        when(mcpToolClient.executeTool(anyString(), any())).thenReturn(
            ToolExecutionResult.error("call-2", "service_status", ToolErrorType.TEMPORARY_UNAVAILABLE,
                true, 2));
        when(chatModelClient.streamModelResponse(anyString(), anyInt(), anyList(), anyList()))
            .thenReturn(Flux.just(toolCallResponse("call-2", "{}")))
            .thenAnswer(invocation -> {
                List<Message> messages = invocation.getArgument(2);
                ToolResponseMessage toolMessage = (ToolResponseMessage) messages.get(messages.size() - 1);
                String responseData = toolMessage.getResponses().get(0).responseData();
                assertThat(responseData).contains("\"status\":\"FAILED\"")
                    .contains("\"description\":\"工具服务暂时不可用\"")
                    .contains("\"result\":null");
                return Flux.just(textResponse("暂时无法确认服务状态。"));
            });

        List<AgentTaskEvent> events = collectEvents(executionService.startAgentLoop(userContext("检查服务状态")));

        AgentTaskEvent completed = findEvent(events, AgentTaskEventType.TOOL_CALL_COMPLETED);
        assertThat(completed.getSuccess()).isFalse();
        assertThat(completed.getContent()).isNull();
        assertThat(completed.getErrorCode()).isNull();
        assertThat(events.get(events.size() - 1).getAnswer()).isEqualTo("暂时无法确认服务状态。");
    }

    @Test
    void shouldExecuteFirstFourCallsAndReturnResultsForEntireRound() {
        // 1. 模型一轮请求六个不同查询；2. 只执行前四个；3. 为六个调用全部回填结果。
        when(mcpToolClient.getAvailableTools()).thenReturn(Mono.just(List.of()));
        mockSuccessfulToolExecution();
        when(chatModelClient.streamModelResponse(anyString(), anyInt(), anyList(), anyList()))
            .thenReturn(Flux.just(multipleToolCallResponse(6)))
            .thenAnswer(invocation -> {
                List<Message> messages = invocation.getArgument(2);
                ToolResponseMessage toolMessage = (ToolResponseMessage) messages.get(messages.size() - 1);
                assertThat(toolMessage.getResponses()).hasSize(6);
                assertThat(toolMessage.getResponses().get(4).responseData())
                    .contains("\"errorType\":\"MODEL_RESPONSE_CALL_LIMIT_EXCEEDED\"");
                assertThat(toolMessage.getResponses().get(5).responseData())
                    .contains("\"errorType\":\"MODEL_RESPONSE_CALL_LIMIT_EXCEEDED\"");
                return Flux.just(textResponse("已完成允许范围内的查询。"));
            });

        List<AgentTaskEvent> events = collectEvents(executionService.startAgentLoop(userContext("批量检查")));

        assertThat(events.stream().filter(event ->
            event.getType() == AgentTaskEventType.TOOL_CALL_COMPLETED)).hasSize(6);
        verify(mcpToolClient, times(4)).executeTool(anyString(), any());
    }

    @Test
    void shouldExecuteValidatedToolsConcurrentlyAndAggregateInModelOrder() {
        // 1、让四个工具同时进入执行阶段；2、制造乱序完成；
        // 3、验证模型结果仍按原始顺序。
        when(mcpToolClient.getAvailableTools()).thenReturn(Mono.just(List.of()));
        CountDownLatch allToolsStarted = new CountDownLatch(4);
        AtomicInteger activeCalls = new AtomicInteger();
        AtomicInteger maximumActiveCalls = new AtomicInteger();
        mockConcurrentToolExecution(allToolsStarted, activeCalls, maximumActiveCalls);
        when(chatModelClient.streamModelResponse(anyString(), anyInt(), anyList(), anyList()))
            .thenReturn(Flux.just(multipleToolCallResponse(4)))
            .thenAnswer(invocation -> {
                List<Message> messages = invocation.getArgument(2);
                ToolResponseMessage toolMessage = (ToolResponseMessage) messages.get(messages.size() - 1);
                assertThat(toolMessage.getResponses()).extracting(
                    ToolResponseMessage.ToolResponse::id)
                    .containsExactly("call-1", "call-2", "call-3", "call-4");
                return Flux.just(textResponse("并发查询完成。"));
            });

        collectEvents(executionService.startAgentLoop(userContext("并发检查四项状态")));

        assertThat(maximumActiveCalls).hasValue(4);
        verify(mcpToolClient, times(4)).executeTool(anyString(), any());
    }

    @Test
    void shouldWaitForNextModelRoundBeforeExecutingServiceScopedTool() {
        // 1、模型同批请求入口定位和实时工具；2、只执行入口定位；
        // 3、验证实时工具收到依赖未满足结果并等待下一轮。
        when(mcpToolClient.getAvailableTools()).thenReturn(Mono.just(List.of()));
        mockSuccessfulToolExecution();
        ChatResponse dependentCalls = toolCallsResponse(List.of(
            new AssistantMessage.ToolCall("call-entry", "function", "findServiceEntry", "{}"),
            new AssistantMessage.ToolCall("call-log", "function", "queryServiceLogs", "{}")));
        when(chatModelClient.streamModelResponse(anyString(), anyInt(), anyList(), anyList()))
            .thenReturn(Flux.just(dependentCalls))
            .thenAnswer(invocation -> {
                List<Message> messages = invocation.getArgument(2);
                ToolResponseMessage toolMessage = (ToolResponseMessage) messages.get(messages.size() - 1);
                assertThat(toolMessage.getResponses()).hasSize(2);
                assertThat(toolMessage.getResponses().get(0).responseData()).contains("\"status\":\"SUCCESS\"");
                assertThat(toolMessage.getResponses().get(1).responseData()).contains("入口服务尚未定位");
                return Flux.just(textResponse("已根据入口服务重新规划实时查询。"));
            });

        List<AgentTaskEvent> events = collectEvents(executionService.startAgentLoop(userContext("检查播放失败")));

        assertThat(events.stream().filter(event ->
            event.getType() == AgentTaskEventType.TOOL_CALL_COMPLETED)).hasSize(2);
        verify(mcpToolClient, times(1)).executeTool(anyString(), any());
    }

    @Test
    void shouldReturnStandardResultWhenToolPoolRejectsExecution() {
        // 1、使用单线程零队列制造确定性容量拒绝；2、验证工具没有回退到调用线程；
        // 3、把标准拒绝结果回填给下一轮模型。
        ToolExecutionProperties constrainedProperties = new ToolExecutionProperties();
        constrainedProperties.setWorkerCount(1);
        constrainedProperties.setQueueCapacity(0);
        constrainedProperties.setMaxConcurrencyPerTask(1);
        constrainedProperties.setMaxQueueWait(Duration.ofSeconds(1));
        replaceToolExecutionScheduler(constrainedProperties);
        CountDownLatch occupiedStarted = new CountDownLatch(1);
        CountDownLatch releaseOccupied = new CountDownLatch(1);
        Future<?> occupiedTask = toolExecutionScheduler.submitTask("log", () -> {
            occupiedStarted.countDown();
            releaseOccupied.await();
            return null;
        });
        try {
            assertThat(occupiedStarted.await(1, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError("等待占用工具线程启动时被中断", exception);
        }
        when(mcpToolClient.getAvailableTools()).thenReturn(Mono.just(List.of()));
        when(chatModelClient.streamModelResponse(anyString(), anyInt(), anyList(), anyList()))
            .thenReturn(Flux.just(toolCallResponse("call-rejected", "{}")))
            .thenAnswer(invocation -> {
                List<Message> messages = invocation.getArgument(2);
                ToolResponseMessage toolMessage = (ToolResponseMessage) messages.get(messages.size() - 1);
                assertThat(toolMessage.getResponses().get(0).responseData())
                    .contains("\"errorType\":\"EXECUTION_REJECTED\"");
                return Flux.just(textResponse("工具资源繁忙，请稍后重试。"));
            });

        try {
            List<AgentTaskEvent> events = collectEvents(executionService.startAgentLoop(userContext("检查状态")));

            assertThat(findEvent(events, AgentTaskEventType.TOOL_CALL_COMPLETED).getSuccess()).isFalse();
            verify(mcpToolClient, never()).executeTool(anyString(), any());
        } finally {
            releaseOccupied.countDown();
            occupiedTask.cancel(true);
        }
    }

    @Test
    void shouldKeepBatchBarrierWhenQueuedToolTimesOut() {
        // 1、让第一个工具占满工作线程；2、让第二个工具排队超时；
        // 3、验证超时只形成独立结果，整批仍等待并回填模型。
        ToolExecutionProperties constrainedProperties = new ToolExecutionProperties();
        constrainedProperties.setWorkerCount(1);
        constrainedProperties.setQueueCapacity(1);
        constrainedProperties.setMaxConcurrencyPerTask(2);
        constrainedProperties.setMaxQueueWait(Duration.ofMillis(30));
        replaceToolExecutionScheduler(constrainedProperties);
        when(mcpToolClient.getAvailableTools()).thenReturn(Mono.just(List.of()));
        when(mcpToolClient.executeTool(anyString(), any())).thenAnswer(invocation -> {
            PreparedToolExecution execution = invocation.getArgument(1);
            if ("call-1".equals(execution.toolCall().id())) {
                try {
                    TimeUnit.MILLISECONDS.sleep(100);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("工具测试被中断", exception);
                }
            }
            return successfulResult(execution.toolCall());
        });
        when(chatModelClient.streamModelResponse(anyString(), anyInt(), anyList(), anyList()))
            .thenReturn(Flux.just(multipleToolCallResponse(2)))
            .thenAnswer(invocation -> {
                List<Message> messages = invocation.getArgument(2);
                ToolResponseMessage toolMessage = (ToolResponseMessage) messages.get(messages.size() - 1);
                assertThat(toolMessage.getResponses()).hasSize(2);
                assertThat(toolMessage.getResponses().get(1).responseData())
                    .contains("\"status\":\"REJECTED\"")
                    .contains(ToolResultDescriptionConstants.EXECUTION_REJECTED);
                return Flux.just(textResponse("一个工具排队超时，但本轮其他结果仍已返回。"));
            });

        List<AgentTaskEvent> events = collectEvents(executionService.startAgentLoop(userContext("批量检查")));

        assertThat(events.get(events.size() - 1).getType()).isEqualTo(AgentTaskEventType.TASK_COMPLETED);
        assertThat(events.stream().filter(event -> event.getType() == AgentTaskEventType.TOOL_CALL_COMPLETED))
            .hasSize(2);
        verify(mcpToolClient, times(1)).executeTool(anyString(), any());
    }

    @Test
    void shouldKeepBatchBarrierWhenOneToolFutureIsCancelled() throws Exception {
        // 1、让一个工具 Future 直接进入取消态；2、让另一个工具正常完成；
        // 3、验证取消只回填未知结果，整批仍进入下一轮模型调用。
        toolExecutionScheduler.close();
        ToolExecutionScheduler cancelledScheduler = org.mockito.Mockito.mock(ToolExecutionScheduler.class);
        AtomicInteger submittedCount = new AtomicInteger();
        when(cancelledScheduler.submitTask(anyString(), any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(1);
            if (submittedCount.incrementAndGet() == 2) {
                FutureTask<Object> cancelled = new FutureTask<>(() -> null);
                cancelled.cancel(false);
                return cancelled;
            }
            FutureTask<Object> completed = new FutureTask<>(() -> callable.call());
            completed.run();
            return completed;
        });
        toolExecutionScheduler = cancelledScheduler;
        executionService = new AgentLoopService(chatModelClient, mcpToolClient, toolCallProperties,
            toolExecutionProperties, toolExecutionScheduler, agentExecutionScheduler, toolExecutionLifecycleService,
            evidenceRegistrationService, agentControlToolProvider, finalReasonGateService, toolResultFormatter,
            new ToolBatchDependencyPlanner());
        when(mcpToolClient.getAvailableTools()).thenReturn(Mono.just(List.of()));
        mockSuccessfulToolExecution();
        when(chatModelClient.streamModelResponse(anyString(), anyInt(), anyList(), anyList()))
            .thenReturn(Flux.just(multipleToolCallResponse(2)))
            .thenAnswer(invocation -> {
                List<Message> messages = invocation.getArgument(2);
                ToolResponseMessage toolMessage = (ToolResponseMessage) messages.get(messages.size() - 1);
                assertThat(toolMessage.getResponses()).hasSize(2);
                assertThat(toolMessage.getResponses().get(1).responseData()).contains("\"status\":\"UNKNOWN\"");
                return Flux.just(textResponse("一个工具已取消，另一个工具结果仍然有效。"));
            });

        List<AgentTaskEvent> events = collectEvents(executionService.startAgentLoop(userContext("取消一个工具")));

        assertThat(events.get(events.size() - 1).getType()).isEqualTo(AgentTaskEventType.TASK_COMPLETED);
        assertThat(events.stream().filter(event -> event.getType() == AgentTaskEventType.TOOL_CALL_COMPLETED))
            .hasSize(2);
        verify(mcpToolClient, times(1)).executeTool(anyString(), any());
    }

    @Test
    void shouldRejectDuplicateToolCallIdsBeforeCreatingExecutionBatch() {
        // 1、模型返回两个相同 toolCallId；2、在持久化和调度前拒绝整批；
        // 3、验证没有产生无法关联的工具调用。
        when(mcpToolClient.getAvailableTools()).thenReturn(Mono.just(List.of()));
        List<AssistantMessage.ToolCall> duplicateCalls = List.of(
            new AssistantMessage.ToolCall("call-1", "function", "service_status", "{\"page\":1}"),
            new AssistantMessage.ToolCall("call-1", "function", "service_status", "{\"page\":2}"));
        when(chatModelClient.streamModelResponse(anyString(), anyInt(), anyList(), anyList()))
            .thenReturn(Flux.just(toolCallsResponse(duplicateCalls)));

        List<AgentTaskEvent> events = collectEvents(executionService.startAgentLoop(userContext("批量检查")));

        assertThat(events.get(events.size() - 1).getType()).isEqualTo(AgentTaskEventType.TASK_FAILED);
        verify(toolExecutionLifecycleService, never()).createPendingExecutions(anyString(), anyList());
        verify(mcpToolClient, never()).executeTool(anyString(), any());
    }

    @Test
    void shouldRejectThirdCanonicalIdenticalCall() {
        // 1. 使用不同 JSON 键顺序发起三次相同查询；2. 只执行前两次；
        // 3. 第三次返回重复限制。
        when(mcpToolClient.getAvailableTools()).thenReturn(Mono.just(List.of()));
        mockSuccessfulToolExecution();
        when(chatModelClient.streamModelResponse(anyString(), anyInt(), anyList(), anyList()))
            .thenReturn(
                Flux.just(toolCallResponse("call-1", "{\"name\":\"order\",\"page\":1}")),
                Flux.just(toolCallResponse("call-2", "{\"page\":1,\"name\":\"order\"}")),
                Flux.just(toolCallResponse("call-3", "{\"name\":\"order\",\"page\":1}")))
            .thenAnswer(invocation -> {
                List<Message> messages = invocation.getArgument(2);
                ToolResponseMessage toolMessage = (ToolResponseMessage) messages.get(messages.size() - 1);
                assertThat(toolMessage.getResponses().get(0).responseData())
                    .contains("\"errorType\":\"REPEATED_CALL_LIMIT_EXCEEDED\"");
                return Flux.just(textResponse("不再重复查询相同条件。"));
            });

        collectEvents(executionService.startAgentLoop(userContext("持续查询相同条件")));

        verify(mcpToolClient, times(2)).executeTool(anyString(), any());
    }

    @Test
    void shouldDisableToolsAfterTaskCallLimitIsReached() {
        // 1、将任务总次数设置为两次；2、一次执行两个查询；
        // 3. 验证下一轮无工具且包含收尾约束。
        toolCallProperties.setMaxCallsPerTask(2);
        toolCallProperties.setMaxCallsPerModelResponse(2);
        toolCallProperties.setMaxRepeatedCalls(2);
        ToolCallback mcpTool = org.mockito.Mockito.mock(ToolCallback.class);
        when(mcpTool.getToolDefinition()).thenReturn(testToolDefinition("service_status"));
        List<ToolCallback> currentMcpTools = List.of(mcpTool);
        when(mcpToolClient.getAvailableTools()).thenReturn(Mono.just(currentMcpTools));
        mockSuccessfulToolExecution();
        when(chatModelClient.streamModelResponse(anyString(), anyInt(), anyList(), anyList()))
            .thenReturn(Flux.just(multipleToolCallResponse(2)))
            .thenAnswer(invocation -> {
                List<Message> messages = invocation.getArgument(2);
                List<ToolCallback> tools = invocation.getArgument(3);
                assertThat(tools).isEmpty();
                assertThat(messages.get(messages.size() - 1)).isInstanceOf(SystemMessage.class);
                assertThat(messages.get(messages.size() - 1).getText())
                    .contains("工具调用次数已经达到上限");
                return Flux.just(textResponse("基于已有结果完成回答。"));
            });

        List<AgentTaskEvent> events = collectEvents(executionService.startAgentLoop(userContext("完成两项检查")));

        assertThat(events.get(events.size() - 1).getType()).isEqualTo(AgentTaskEventType.TASK_COMPLETED);
        verify(mcpToolClient).prepareExecutions(anyList(), anyList());
        verify(mcpToolClient, times(2)).executeTool(anyString(), any());
    }

    @Test
    void shouldFailWhenFinalAnswerOnlyRoundStillRequestsTool() {
        // 1、用尽一次工具调用次数；2、最终回答阶段仍产生工具调用；
        // 3、验证任务安全结束。
        toolCallProperties.setMaxCallsPerTask(1);
        toolCallProperties.setMaxCallsPerModelResponse(1);
        toolCallProperties.setMaxRepeatedCalls(1);
        when(mcpToolClient.getAvailableTools()).thenReturn(Mono.just(List.of()));
        mockSuccessfulToolExecution();
        when(chatModelClient.streamModelResponse(anyString(), anyInt(), anyList(), anyList())).thenReturn(
            Flux.just(toolCallResponse("call-1", "{}")),
            Flux.just(toolCallResponse("call-2", "{}")));

        List<AgentTaskEvent> events = collectEvents(executionService.startAgentLoop(userContext("持续检查")));

        AgentTaskEvent failedEvent = events.get(events.size() - 1);
        assertThat(failedEvent.getType()).isEqualTo(AgentTaskEventType.TASK_FAILED);
        assertThat(failedEvent.getErrorCode()).isEqualTo(AgentErrorCode.TOOL_CALL_LIMIT_EXCEEDED.getCode());
        verify(mcpToolClient).executeTool(anyString(), any());
    }

    @Test
    void shouldEmitFailureEventWhenMcpToolsCannotBeLoaded() {
        // 1、模拟无法读取 MCP 工具；2、让模型在无工具模式下继续判断；
        // 3、验证模型收到结构化状态。
        when(mcpToolClient.getAvailableTools())
            .thenReturn(Mono.error(
                AgentException.dependencyUnavailable("服务暂时繁忙，请稍后重试")));
        AtomicReference<List<Message>> receivedMessages = new AtomicReference<>();
        when(chatModelClient.streamModelResponse(anyString(), anyInt(), anyList(), anyList()))
            .thenAnswer(invocation -> {
                receivedMessages.set(invocation.getArgument(2));
                return Flux.just(textResponse("当前无法确认服务状态，请稍后重试。"));
            });

        List<AgentTaskEvent> events = collectEvents(executionService.startAgentLoop(userContext("检查服务状态")));

        assertThat(events).extracting(AgentTaskEvent::getType)
            .containsExactly(AgentTaskEventType.TASK_STARTED, AgentTaskEventType.CONTENT_DELTA,
                AgentTaskEventType.TASK_COMPLETED);
        assertThat(receivedMessages.get()).anySatisfy(message ->
            assertThat(message.getText()).contains("\"status\":\"FAILED\"")
                .contains("工具定义暂时不可用，当前不能安全调用工具"));
        verify(chatModelClient).streamModelResponse(anyString(), anyInt(), anyList(), anyList());
    }

    @Test
    void shouldTellModelWhenToolRegistryRefreshFailsAfterToolExecution() {
        // 1、首轮使用旧工具定义；2、下一轮刷新失败；
        // 3、让模型在无工具模式下明确说明无法确认。
        ToolCallback oldTool = org.mockito.Mockito.mock(ToolCallback.class);
        when(oldTool.getToolDefinition()).thenReturn(testToolDefinition("service_status"));
        when(mcpToolClient.getAvailableTools()).thenReturn(
            Mono.just(List.of(oldTool)), Mono.error(AgentException.dependencyUnavailable("刷新失败")));
        mockSuccessfulToolExecution();
        AtomicInteger modelCallNumber = new AtomicInteger();
        AtomicReference<List<Message>> fallbackMessages = new AtomicReference<>();
        when(chatModelClient.streamModelResponse(anyString(), anyInt(), anyList(), anyList()))
            .thenAnswer(invocation -> {
                if (modelCallNumber.getAndIncrement() == 0) {
                    return Flux.just(toolCallResponse("call-refresh", "{}"));
                }
                fallbackMessages.set(invocation.getArgument(2));
                return Flux.just(textResponse("工具定义暂时不可用，当前无法确认。"));
            });

        List<AgentTaskEvent> events = collectEvents(executionService.startAgentLoop(userContext("检查服务状态")));

        assertThat(events.get(events.size() - 1).getType()).isEqualTo(AgentTaskEventType.TASK_COMPLETED);
        assertThat(fallbackMessages.get()).anySatisfy(message ->
            assertThat(message.getText()).contains("\"status\":\"FAILED\"")
                .contains("工具定义暂时不可用，当前不能安全调用工具"));
        verify(chatModelClient, times(2)).streamModelResponse(anyString(), anyInt(), anyList(), anyList());
    }

    /** 1、保留全部前置拒绝；2、为允许调用创建已经冻结的测试执行计划。 */
    private List<PreparedToolExecution> prepareTestExecutions(List<ToolCallValidationResult> decisions) {
        ToolCallback toolCallback = org.mockito.Mockito.mock(ToolCallback.class);
        return decisions.stream().map(decision -> {
            if (!decision.isAllowed()) {
                return PreparedToolExecution.rejected(decision.toolCall(), decision.rejectionType());
            }
            String arguments = decision.toolCall().arguments() == null ? "{}" : decision.toolCall().arguments();
            return PreparedToolExecution.executable(
                decision.toolCall(), toolCallback, arguments, "test-schema-hash");
        }).toList();
    }

    /** 创建具有完整名称的工具定义，保证 Harness 的重名校验可以运行。 */
    private ToolDefinition testToolDefinition(String name) {
        return testToolDefinition(name, "{\"type\":\"object\"}");
    }

    /** 创建带指定参数结构的工具定义，用于验证 Schema 变化后的任务内刷新。 */
    private ToolDefinition testToolDefinition(String name, String inputSchema) {
        return ToolDefinition.builder().name(name).description("测试工具")
            .inputSchema(inputSchema).build();
    }

    /**
     * 准备步骤：1. 根据模型工具调用返回成功结果；2. 保留调用标识和名称供结果关联。
     */
    private void mockSuccessfulToolExecution() {
        when(mcpToolClient.executeTool(anyString(), any())).thenAnswer(invocation -> {
            PreparedToolExecution execution = invocation.getArgument(1);
            AssistantMessage.ToolCall toolCall = execution.toolCall();
            return successfulResult(toolCall);
        });
    }

    /** 1、构造结构化业务结果；2、返回模型协议要求的成功结果。 */
    private ToolExecutionResult successfulResult(AssistantMessage.ToolCall toolCall) {
        return ToolExecutionResult.success(toolCall.id(), toolCall.name(), ToolResultStatus.SUCCESS,
            ToolResultDescriptionConstants.SUCCESS,
            new ObjectMapper().createObjectNode().put("serviceStatus", "UP"), 1);
    }

    /** 构造 Harness 已接受的任务结果工具响应。 */
    private ToolExecutionResult acceptedOutcomeResult(PreparedToolExecution execution, TaskOutcome outcome) {
        return ToolExecutionResult.success(execution.toolCall().id(), execution.toolCall().name(),
            ToolResultStatus.SUCCESS, "任务结果已接受",
            new ObjectMapper().createObjectNode().put("accepted", true).put("outcome", outcome.name()), 1);
    }

    /**
     * 准备步骤：1、记录同时执行数量；2、等待四个调用全部开始；
     * 3、按相反时长完成，验证汇聚不依赖完成顺序。
     */
    private void mockConcurrentToolExecution(CountDownLatch allToolsStarted,
        AtomicInteger activeCalls, AtomicInteger maximumActiveCalls) {
        when(mcpToolClient.executeTool(anyString(), any())).thenAnswer(invocation -> {
            PreparedToolExecution execution = invocation.getArgument(1);
            AssistantMessage.ToolCall toolCall = execution.toolCall();
            int currentActiveCalls = activeCalls.incrementAndGet();
            maximumActiveCalls.accumulateAndGet(currentActiveCalls, Math::max);
            allToolsStarted.countDown();
            try {
                if (!allToolsStarted.await(2, TimeUnit.SECONDS)) {
                    throw new AssertionError("四个工具没有在并发窗口内全部启动");
                }
                int callNumber = Integer.parseInt(toolCall.id().substring("call-".length()));
                TimeUnit.MILLISECONDS.sleep((5L - callNumber) * 20L);
                return successfulResult(toolCall);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AssertionError("并发工具测试被中断", exception);
            } finally {
                activeCalls.decrementAndGet();
            }
        });
    }

    /** 1、关闭当前测试调度器；2、按新容量配置重建服务。 */
    private void replaceToolExecutionScheduler(ToolExecutionProperties properties) {
        toolExecutionScheduler.close();
        toolExecutionProperties = properties;
        toolExecutionScheduler = new ToolExecutionScheduler(properties, new SimpleMeterRegistry());
        executionService = new AgentLoopService(chatModelClient, mcpToolClient, toolCallProperties,
            toolExecutionProperties, toolExecutionScheduler, agentExecutionScheduler, toolExecutionLifecycleService,
            evidenceRegistrationService, agentControlToolProvider, finalReasonGateService, toolResultFormatter,
            new ToolBatchDependencyPlanner());
    }

    /**
     * 执行步骤：1. 使用 StepVerifier 订阅完整事件流；2. 保存事件；3. 返回给断言使用。
     */
    private List<AgentTaskEvent> collectEvents(Flux<AgentTaskEvent> eventFlux) {
        AtomicReference<List<AgentTaskEvent>> events = new AtomicReference<>();
        StepVerifier.create(eventFlux.collectList()).assertNext(events::set).verifyComplete();
        return events.get();
    }

    /**
     * 执行步骤：1. 按类型搜索事件；2. 缺失时使测试立即失败。
     */
    private AgentTaskEvent findEvent(List<AgentTaskEvent> events, AgentTaskEventType type) {
        return events.stream().filter(event -> event.getType() == type).findFirst().orElseThrow();
    }

    /**
     * 构造步骤：1. 创建模型文本消息；2. 包装为单个响应块。
     */
    private ChatResponse textResponse(String content) {
        return response(new AssistantMessage(content));
    }

    /**
     * 构造步骤：1. 创建单个 MCP 工具调用；2. 包装为模型响应块。
     */
    private ChatResponse toolCallResponse(String callId, String arguments) {
        return toolCallResponse(callId, "service_status", arguments);
    }

    /** 使用指定工具名称构造单个模型工具调用。 */
    private ChatResponse toolCallResponse(String callId, String toolName, String arguments) {
        AssistantMessage.ToolCall toolCall = new AssistantMessage.ToolCall(callId, "function", toolName, arguments);
        return toolCallsResponse(List.of(toolCall));
    }

    /**
     * 构造步骤：1. 按数量创建不同参数的查询调用；2. 包装为模型响应块。
     */
    private ChatResponse multipleToolCallResponse(int callCount) {
        List<AssistantMessage.ToolCall> toolCalls = new ArrayList<>();
        for (int index = 1; index <= callCount; index++) {
            toolCalls.add(new AssistantMessage.ToolCall(
                "call-" + index, "function", "service_status", "{\"page\":" + index + "}"));
        }
        return toolCallsResponse(toolCalls);
    }

    /**
     * 构造步骤：1. 接收工具调用列表；2. 创建完整助手消息和响应。
     */
    private ChatResponse toolCallsResponse(List<AssistantMessage.ToolCall> toolCalls) {
        AssistantMessage message = AssistantMessage.builder().content("").toolCalls(toolCalls).build();
        return response(message);
    }

    /**
     * 构造步骤：1. 接收模型消息；2. 包装为 Spring AI ChatResponse。
     */
    private ChatResponse response(AssistantMessage message) {
        return new ChatResponse(List.of(new Generation(message)));
    }

    /**
     * 构造步骤：1. 创建用户消息；2. 包装为一次 Agent 请求。
     */
    private AgentExecutionContext userContext(String content) {
        ToolCallLimitTracker limitTracker = new ToolCallLimitTracker(toolCallProperties, comparisonKeyGenerator);
        List<Message> messages = List.of(new SystemMessage("系统约束"), new UserMessage(content));
        return new AgentExecutionContext("task-test", "conversation-test", 1L, 2L,
            messages, System.nanoTime(), limitTracker);
    }

    /** 创建已经通过最终原因门禁的排查上下文，用于验证纯文本流式输出。 */
    private AgentExecutionContext resolvedContext(String content) {
        AgentExecutionContext context = userContext(content);
        context.acceptTaskOutcome(TaskOutcome.RESOLVED, null);
        return context;
    }

    /**
     * 1、创建知识答疑消息；2、显式标记会话模式；
     * 3、验证执行分支不依赖问题编号猜测。
     */
    private AgentExecutionContext knowledgeContext(String content) {
        ToolCallLimitTracker limitTracker = new ToolCallLimitTracker(toolCallProperties, comparisonKeyGenerator);
        List<Message> messages = List.of(new SystemMessage("系统约束"), new UserMessage(content));
        return new AgentExecutionContext("task-knowledge", "conversation-test", 1L, 2L,
            messages, ConversationMode.KNOWLEDGE, null, null, 0, System.nanoTime(), limitTracker);
    }
}
