package com.aiagent.agent.core;

import com.aiagent.agent.config.properties.AppProperties.ToolExecutionProperties;
import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.client.ChatModelClient;
import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.config.task.AgentExecutionScheduler;
import com.aiagent.agent.config.tool.ToolExecutionScheduler;
import com.aiagent.agent.conversation.enums.ConversationMode;
import com.aiagent.agent.problem.service.EvidenceRegistrationService;
import com.aiagent.agent.problem.service.FinalReasonGateService;
import com.aiagent.agent.task.enums.TaskOutcome;
import com.aiagent.agent.task.event.AgentTaskEvent;
import com.aiagent.agent.task.event.AgentTaskStage;
import com.aiagent.agent.task.event.ToolExecutionResponse;
import com.aiagent.agent.task.service.ToolDisplayResolver;
import com.aiagent.agent.task.service.ToolExecutionLifecycleService;
import com.aiagent.agent.tool.internal.AgentControlToolProvider;
import com.aiagent.agent.tool.mcp.service.McpToolService;
import com.aiagent.agent.tool.model.PreparedToolExecution;
import com.aiagent.agent.tool.model.ToolCallValidationResult;
import com.aiagent.agent.tool.model.ToolErrorType;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.service.ToolBatchDependencyPlanner;
import com.aiagent.agent.tool.service.ToolResultFormatter;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.HashMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;

/**
 * Agent 循环服务，负责把模型、工具和任务结果串成一条可阅读的 Harness 主流程。
 *
 * <p>核心步骤只有四步：1、调用模型；2、没有工具调用时结束；
 * 3、有工具调用时执行整批工具；4、把工具结果追加回消息并进入下一轮模型调用。
 * Flux 只负责模型增量和外层事件适配，工具批次仍使用普通 Java while。</p>
 */
@Slf4j
@Service
public class AgentLoopService {

    private static final String TOOL_CALL_LIMIT_REACHED_PROMPT =
        "工具调用次数已经达到上限。不得继续调用任何工具，必须基于已有证据"
            + "选择任务结束方式；有通过门禁的最终原因时调用 recordFinalReason，"
            + "否则调用 submitTaskOutcome。信息不足时必须提交 NO_CONCLUSION，禁止编造结果。";
    private static final String KNOWLEDGE_TOOL_CALL_LIMIT_REACHED_PROMPT =
        "知识检索次数已经达到上限。不得继续调用任何工具，必须基于已经检索到的资料"
            + "整理回答；资料不足时明确说明信息限制，禁止编造事实。";
    private static final String TASK_OUTCOME_REQUIRED_PROMPT =
        "问题排查任务不能用未声明用途的纯文本结束。"
            + "请先单独调用 recordFinalReason 提交最终原因，"
            + "或者调用 submitTaskOutcome 提交 CONTINUE、NEED_USER_CONFIRMATION、NO_CONCLUSION。";
    /** 知识答疑采用默认拒绝策略，新增 MCP 工具不会自动获得知识问答权限。 */
    private static final Set<String> KNOWLEDGE_TOOL_ALLOWLIST = Set.of("rag.search_knowledge");
    private static final int MAX_TASK_OUTCOME_RETRIES = 2;

    private final ChatModelClient chatModelClient;
    private final McpToolService mcpToolService;
    private final ToolCallProperties toolCallProperties;
    private final ToolExecutionProperties toolExecutionProperties;
    private final ToolExecutionScheduler toolExecutionScheduler;
    private final AgentExecutionScheduler agentExecutionScheduler;
    private final ToolExecutionLifecycleService toolExecutionLifecycleService;
    private final EvidenceRegistrationService evidenceRegistrationService;
    private final AgentControlToolProvider internalToolProvider;
    private final FinalReasonGateService finalReasonGateService;
    private final ToolResultFormatter toolResultFormatter;
    private final ToolBatchDependencyPlanner toolBatchDependencyPlanner;

    public AgentLoopService(ChatModelClient chatModelClient, McpToolService mcpToolService,
        ToolCallProperties toolCallProperties, ToolExecutionProperties toolExecutionProperties,
        ToolExecutionScheduler toolExecutionScheduler, AgentExecutionScheduler agentExecutionScheduler,
        ToolExecutionLifecycleService toolExecutionLifecycleService,
        EvidenceRegistrationService evidenceRegistrationService, AgentControlToolProvider internalToolProvider,
        FinalReasonGateService finalReasonGateService, ToolResultFormatter toolResultFormatter,
        ToolBatchDependencyPlanner toolBatchDependencyPlanner) {
        this.chatModelClient = chatModelClient;
        this.mcpToolService = mcpToolService;
        this.toolCallProperties = toolCallProperties;
        this.toolExecutionProperties = toolExecutionProperties;
        this.toolExecutionScheduler = toolExecutionScheduler;
        this.agentExecutionScheduler = agentExecutionScheduler;
        this.toolExecutionLifecycleService = toolExecutionLifecycleService;
        this.evidenceRegistrationService = evidenceRegistrationService;
        this.internalToolProvider = internalToolProvider;
        this.finalReasonGateService = finalReasonGateService;
        this.toolResultFormatter = toolResultFormatter;
        this.toolBatchDependencyPlanner = toolBatchDependencyPlanner;
    }

    /**
     * 启动一次 Agent 主循环，并把循环事件适配成 WebFlux Flux。
     *
     * <p>这是异步适配入口，真正的业务主线在 {@link #executeLoop(AgentExecutionContext, FluxSink)}：
     * 1、把循环提交到 Agent 专用线程池；2、逐个发送模型和工具事件；
     * 3、正常完成或失败时关闭事件流。</p>
     */
    public Flux<AgentTaskEvent> startAgentLoop(AgentExecutionContext context) {
        return Flux.create(sink -> {
            sink.next(AgentTaskEvent.taskStarted(context.getTaskId(), context.getConversationId(),
                context.getUserMessageId(), context.getAssistantMessageId(), initialStage(context).getDisplayText()));
            AtomicReference<Future<?>> execution = new AtomicReference<>();
            try {
                execution.set(agentExecutionScheduler.submit(() -> {
                    try {
                        executeLoop(context, sink);
                    } catch (Throwable exception) {
                        if (!sink.isCancelled()) {
                            sink.next(createFailedEvent(context, exception));
                            sink.complete();
                        }
                    }
                }));
            } catch (RuntimeException exception) {
                sink.next(createFailedEvent(context, exception));
                sink.complete();
                return;
            }
            sink.onDispose(() -> cancelExecution(execution));
        });
    }

    /**
     * Agent 最小闭环和真正的主循环，保持每轮严格遵循模型、工具、结果、下一轮模型的顺序。
     * 执行步骤：1、调用模型；2、处理无工具响应或执行完整工具批次；
     * 3、刷新下一轮可用工具；4、任务完成后关闭事件流。
     *
     * <p>为什么使用 while：每一轮都必须等待完整模型响应和整批工具结果，
     * 循环比异步递归更能表达真实执行顺序；也方便在这里叠加次数限制、证据门禁、取消和工具刷新。</p>
     *
     * <p>阅读提示：这里的 while 就是最小闭环，向下看
     * {@link #streamModelRound} 和 {@link #executeTools} 即可找到模型与工具调用。</p>
     */
    private void executeLoop(AgentExecutionContext context, FluxSink<AgentTaskEvent> sink) {
        AgentLoopState state = new AgentLoopState(loadTools(context));
        while (!sink.isCancelled()) {
            emitKnowledgeStage(context, sink, state.modelRequestNumber());
            AssistantMessage modelMessage = streamModelRound(context, state.toolList().tools(),
                state.modelRequestNumber(), sink);
            context.addModelMessage(modelMessage);
            if (!modelMessage.hasToolCalls()) {
                if (handleNoToolResponse(context, modelMessage, sink, state)) {
                    return;
                }
                continue;
            }
            validateToolCallPhase(modelMessage, state);
            executeTools(context, modelMessage.getToolCalls(), state.toolList().tools(), sink, state.modelRequestNumber());
            sink.next(AgentTaskEvent.stageChanged(context.getTaskId(), afterToolStage(context).getDisplayText()));
            refreshLoopState(context, state);
            state.nextModelRequest();
        }
    }

    /** 知识答疑从第二轮开始提示客户端正在整理检索结果。 */
    private void emitKnowledgeStage(AgentExecutionContext context, FluxSink<AgentTaskEvent> sink,
        int modelRequestNumber) {
        if (modelRequestNumber > 1 && context.getMode() == ConversationMode.KNOWLEDGE) {
            sink.next(AgentTaskEvent.stageChanged(context.getTaskId(),
                AgentTaskStage.KNOWLEDGE_ORGANIZING.getDisplayText()));
        }
    }

    /**
     * 处理模型未调用工具的响应。
     * 执行步骤：1、识别兼容期已持久化结论；2、确认这是最终回答；
     * 3、只发布最终文本；4、生成任务完成事件。
     */
    private boolean handleNoToolResponse(AgentExecutionContext context, AssistantMessage modelMessage,
        FluxSink<AgentTaskEvent> sink, AgentLoopState state) {
        acceptPersistedFinalReasonIfPresent(context);
        if (context.getMode() == ConversationMode.PROBLEM && context.getTaskOutcome() == null) {
            if (state.taskOutcomeRetryCount() >= MAX_TASK_OUTCOME_RETRIES) {
                throw AgentException.conflict("模型未按任务结果协议选择结束方式");
            }
            context.addSystemMessage(new SystemMessage(TASK_OUTCOME_REQUIRED_PROMPT));
            state.retryTaskOutcome();
            return false;
        }
        sink.next(createFinalResponse(context, modelMessage));
        sink.complete();
        return true;
    }

    /** 校验当前模型轮次是否仍允许执行返回的工具调用。 */
    private void validateToolCallPhase(AssistantMessage modelMessage, AgentLoopState state) {
        if (state.finalResponseOnly()) {
            throw AgentException.toolCallLimitExceeded(toolCallProperties.getMaxCallsPerTask());
        }
        if (state.terminalToolsOnly() && !isSingleTerminalToolCall(modelMessage.getToolCalls())) {
            throw AgentException.toolCallLimitExceeded(toolCallProperties.getMaxCallsPerTask());
        }
    }

    /**
     * 根据工具批次结果刷新下一轮能力边界。
     * 执行步骤：1、已取得结果许可时只允许生成回答；2、额度耗尽时按模式降权；
     * 3、仍可排查时重新读取工具注册表。
     */
    private void refreshLoopState(AgentExecutionContext context, AgentLoopState state) {
        if (context.getTaskOutcome() != null) {
            state.allowFinalResponseOnly();
            return;
        }
        if (!context.isToolCallLimitReached()) {
            state.useTools(loadTools(context));
            return;
        }
        if (context.getMode() == ConversationMode.KNOWLEDGE) {
            context.addSystemMessage(new SystemMessage(KNOWLEDGE_TOOL_CALL_LIMIT_REACHED_PROMPT));
            state.allowFinalResponseOnly();
            return;
        }
        context.addSystemMessage(new SystemMessage(TOOL_CALL_LIMIT_REACHED_PROMPT));
        state.allowTerminalTools(ToolList.available(internalToolProvider.getTerminalTools()));
    }

    /**
     * 功能：消费一轮模型增量，并组装成下一轮工具判断所需的完整助手消息。
     * 输入：任务上下文、工具列表和模型轮次。
     * 输出：包含完整文本和完整工具调用参数的助手消息。
     * 执行步骤：1、在模型专用执行线程订阅流；2、暂存文本和工具调用；
     * 3、逐块发布模型文本；4、等待本轮流结束并组装完整助手消息。
     */
    private AssistantMessage streamModelRound(AgentExecutionContext context, List<ToolCallback> tools,
        int modelRequestNumber, FluxSink<AgentTaskEvent> sink) {
        StringBuilder content = new StringBuilder();
        Map<String, ToolCallAccumulator> toolCalls = new LinkedHashMap<>();
        Map<Integer, String> toolCallPositionKeys = new HashMap<>();
        List<ChatResponse> responses = chatModelClient.streamModelResponse(context.getTaskId(), modelRequestNumber,
            context.getMessages(), tools)
            .doOnNext(response -> collectModelChunk(response, context, sink, content, toolCalls,
                toolCallPositionKeys))
            // Agent 专用线程池已隔离模型调用，这里只在该线程等待；
            // 避免 WebFlux EventLoop 阻塞。
            .collectList().block();
        List<AssistantMessage.ToolCall> completeToolCalls = toolCalls.values().stream()
            .map(ToolCallAccumulator::toToolCall).toList();
        return AssistantMessage.builder().content(content.toString()).toolCalls(completeToolCalls).build();
    }

    /** 收集一个模型响应块，同时把文本增量直接发送给客户端。 */
    private void collectModelChunk(ChatResponse response, AgentExecutionContext context,
        FluxSink<AgentTaskEvent> sink, StringBuilder content, Map<String, ToolCallAccumulator> toolCalls,
        Map<Integer, String> toolCallPositionKeys) {
        // 流结束时可能只有元数据没有助手消息，这类块不能中断已经产生的有效回答。
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            return;
        }
        AssistantMessage message = response.getResult().getOutput();
        String text = message.getText();
        if (text != null && !text.isEmpty()) {
            content.append(text);
            emitModelText(context, text, sink);
        }
        Map<String, Integer> chunkCallCounts = new HashMap<>();
        for (int position = 0; position < message.getToolCalls().size(); position++) {
            AssistantMessage.ToolCall toolCall = message.getToolCalls().get(position);
            String baseKey = toolCall.id();
            if (baseKey == null || baseKey.isBlank()) {
                toolCallPositionKeys.putIfAbsent(position, "index-" + position);
                baseKey = toolCallPositionKeys.get(position);
            } else {
                toolCallPositionKeys.put(position, baseKey);
            }
            int occurrence = chunkCallCounts.merge(baseKey, 1, Integer::sum) - 1;
            String key = occurrence == 0 ? baseKey : baseKey + "#" + occurrence;
            toolCalls.computeIfAbsent(key, ignored -> new ToolCallAccumulator(toolCall.id(), toolCall.type()))
                .append(toolCall);
        }
    }

    /**
     * 功能：读取本轮模型可以使用的工具，并准备工具注册表不可用时的降级状态。
     * 输入：当前 Agent 上下文，用于确定对话模式和任务编号。
     * 输出：工具列表；工具注册表异常时返回空列表并标记为不可用。
     * 执行步骤：1、检查模型配置；2、读取外部工具；
     * 3、按对话模式合并内部工具；4、异常时回填结构化提示。
     */
    private ToolList loadTools(AgentExecutionContext context) {
        chatModelClient.checkModelConfigured();
        List<ToolCallback> internalTools = context.getMode() == ConversationMode.PROBLEM
            ? internalToolProvider.getTools() : List.of();
        try {
            List<ToolCallback> externalTools = mcpToolService.listAvailableToolsSync();
            if (context.getMode() == ConversationMode.KNOWLEDGE) {
                return ToolList.available(selectKnowledgeTools(externalTools));
            }
            return ToolList.available(mergeTools(externalTools, internalTools));
        } catch (RuntimeException exception) {
            appendToolRegistryFailure(context, exception);
            return ToolList.available(internalTools);
        }
    }

    /**
     * 知识答疑只选择明确授权的知识检索工具，避免新增外部工具后意外扩大模型权限。
     * 执行步骤：1、读取 MCP 工具名称；2、按知识模式白名单过滤；
     * 3、返回不可修改的工具列表。
     */
    private List<ToolCallback> selectKnowledgeTools(List<ToolCallback> tools) {
        return tools.stream().filter(tool -> KNOWLEDGE_TOOL_ALLOWLIST.contains(
            tool.getToolDefinition().name())).toList();
    }

    /**
     * 功能：合并外部工具和内部证据工具，并保证工具名称唯一。
     * 输入：外部工具列表和内部工具列表。
     * 输出：按外部工具在前、内部工具在后的只读工具列表；重名时返回异常。
     * 执行步骤：1、记录外部工具名称；2、检查内部工具是否重名；
     * 3、生成不可修改的合并列表。
     */
    private List<ToolCallback> mergeTools(List<ToolCallback> externalTools, List<ToolCallback> internalTools) {
        Set<String> names = new HashSet<>();
        externalTools.forEach(tool -> names.add(tool.getToolDefinition().name()));
        for (ToolCallback tool : internalTools) {
            if (!names.add(tool.getToolDefinition().name())) {
                throw AgentException.dependencyUnavailable("外部工具与内部工具重名");
            }
        }
        return java.util.stream.Stream.concat(externalTools.stream(), internalTools.stream()).toList();
    }

    /**
     * 功能：把模型返回的完整文本转换为客户端可展示的内容事件。
     * 输入：当前任务上下文和模型助手消息。
     * 输出：有文本时发送一个内容事件；空文本不发送事件。
     * 执行步骤：1、读取模型文本；2、记录首个内容耗时；3、发送内容增量事件。
     */
    private void emitModelText(AgentExecutionContext context, String text, FluxSink<AgentTaskEvent> sink) {
        if (text == null || text.isBlank()) {
            return;
        }
        if (context.markFirstContentOutput()) {
            log.info("Agent 接口首字耗时，taskId={}，elapsedMs={}", context.getTaskId(),
                context.getRequestElapsedMillis());
        }
        sink.next(AgentTaskEvent.contentDelta(context.getTaskId(), text,
            generatedContentStage(context).getDisplayText()));
    }

    /**
     * 执行一轮模型返回的全部工具调用，并在批次屏障完成后统一回填消息。
     *
     * <p>执行步骤：1、校验调用标识和参数；2、创建 PENDING 记录；3、按并发上限执行；
     * 4、等待本轮全部工具终态；5、按模型原始顺序追加工具结果。</p>
     */
    private void executeTools(AgentExecutionContext context, List<AssistantMessage.ToolCall> toolCalls,
        List<ToolCallback> tools, FluxSink<AgentTaskEvent> sink, int modelRound) {
        validateToolCallIds(toolCalls);
        List<ToolCallValidationResult> decisions = isSingleTerminalToolCall(toolCalls)
            ? List.of(ToolCallValidationResult.allowed(toolCalls.get(0)))
            : context.evaluateToolCalls(toolCalls);
        if (context.getMode() == ConversationMode.PROBLEM) {
            decisions = toolBatchDependencyPlanner.plan(decisions);
        }
        List<PreparedToolExecution> prepared = mcpToolService.prepareExecutions(decisions, tools);
        createPendingExecutions(context, prepared);
        sink.next(AgentTaskEvent.stageChanged(context.getTaskId(), toolStage(context, toolCalls).getDisplayText()));
        List<ToolResultWithPlan> results = executePreparedTools(context, prepared, toolCalls, sink, modelRound);
        appendToolResults(context, results);
        applyAcceptedTaskOutcome(context, results);
    }

    /** 按任务并发上限分批执行工具，并等待每批全部进入终态。 */
    private List<ToolResultWithPlan> executePreparedTools(AgentExecutionContext context,
        List<PreparedToolExecution> prepared, List<AssistantMessage.ToolCall> toolCalls,
        FluxSink<AgentTaskEvent> sink, int modelRound) {
        List<ToolResultWithPlan> results = new ArrayList<>();
        int concurrency = toolExecutionProperties.getMaxConcurrencyPerTask();
        for (int start = 0; start < prepared.size(); start += concurrency) {
            int end = Math.min(start + concurrency, prepared.size());
            executePreparedBatch(context, prepared, toolCalls, start, end, sink, modelRound, results);
        }
        return results;
    }

    /**
     * 提交并汇聚一个相互独立的工具批次。
     * 执行步骤：1、逐个提交并转换拒绝结果；2、等待已提交工具；
     * 3、发送每个工具的独立终态事件。
     */
    private void executePreparedBatch(AgentExecutionContext context, List<PreparedToolExecution> prepared,
        List<AssistantMessage.ToolCall> toolCalls, int start, int end, FluxSink<AgentTaskEvent> sink,
        int modelRound, List<ToolResultWithPlan> results) {
        List<SubmittedTool> submittedTools = new ArrayList<>();
        for (int index = start; index < end; index++) {
            PreparedToolExecution execution = prepared.get(index);
            int toolIndex = index;
            sink.next(AgentTaskEvent.toolCallStarted(context.getTaskId(), execution.toolCall().id(),
                execution.toolCall().name(), toolStage(context, toolCalls).getDisplayText(),
                ToolDisplayResolver.displayName(execution.toolCall().name())));
            try {
                Future<ToolResultWithPlan> future = toolExecutionScheduler.submitTask(
                    execution.toolCall().name(), () ->
                        new ToolResultWithPlan(toolIndex, runTool(context, execution, modelRound)));
                submittedTools.add(new SubmittedTool(toolIndex, execution, future));
            } catch (RuntimeException exception) {
                ToolExecutionResult rejected = createToolFailure(context, execution.toolCall(),
                    System.nanoTime(), exception);
                saveToolState(context, rejected);
                results.add(new ToolResultWithPlan(toolIndex, rejected));
                sink.next(AgentTaskEvent.toolCallCompleted(context.getTaskId(), toToolResponse(rejected)));
            }
        }
        for (SubmittedTool submittedTool : submittedTools) {
            ToolResultWithPlan result = waitForTool(context, submittedTool);
            results.add(result);
            sink.next(AgentTaskEvent.toolCallCompleted(context.getTaskId(), toToolResponse(result.result())));
        }
    }

    /** 结束工具不占用外部查询预算，保证查询次数耗尽后仍能安全收敛任务。 */
    private boolean isSingleTerminalToolCall(List<AssistantMessage.ToolCall> toolCalls) {
        return toolCalls.size() == 1 && isTerminalTool(toolCalls.get(0).name());
    }

    /** 识别会为当前任务生成结束许可的内部工具。 */
    private boolean isTerminalTool(String toolName) {
        return AgentControlToolProvider.RECORD_FINAL_REASON.equals(toolName)
            || AgentControlToolProvider.SUBMIT_TASK_OUTCOME.equals(toolName);
    }

    /**
     * 在工具批次屏障之后统一接受任务结果，避免并发分支修改普通执行上下文。
     * 执行步骤：1、只读取成功的结束工具；2、解析 Harness 已接受的结果；
     * 3、最终原因映射为 RESOLVED，其他结果读取 TaskOutcome；4、保存等待数据。
     */
    private void applyAcceptedTaskOutcome(AgentExecutionContext context, List<ToolResultWithPlan> results) {
        for (ToolResultWithPlan plannedResult : results) {
            ToolExecutionResult result = plannedResult.result();
            if (!result.isSuccess() || result.getResult() == null
                || !result.getResult().path("accepted").asBoolean(false)) {
                continue;
            }
            if (AgentControlToolProvider.RECORD_FINAL_REASON.equals(result.getToolName())) {
                context.acceptTaskOutcome(TaskOutcome.RESOLVED, null);
                continue;
            }
            if (!AgentControlToolProvider.SUBMIT_TASK_OUTCOME.equals(result.getToolName())) {
                continue;
            }
            TaskOutcome outcome = TaskOutcome.valueOf(result.getResult().path("outcome").asText());
            String waitingData = outcome == TaskOutcome.NEED_USER_CONFIRMATION
                ? result.getResult().toString() : null;
            context.acceptTaskOutcome(outcome, waitingData);
        }
    }

    /** 返回任务开始阶段，按模式建立用户可理解的进度语义。 */
    private AgentTaskStage initialStage(AgentExecutionContext context) {
        return context.getMode() == ConversationMode.KNOWLEDGE
            ? AgentTaskStage.KNOWLEDGE_UNDERSTANDING : AgentTaskStage.PROBLEM_ANALYZING;
    }

    /** 返回工具执行阶段，问题排查入口工具和普通排查工具分开表达。 */
    private AgentTaskStage toolStage(AgentExecutionContext context,
        List<AssistantMessage.ToolCall> toolCalls) {
        if (context.getMode() == ConversationMode.KNOWLEDGE) {
            return AgentTaskStage.KNOWLEDGE_RETRIEVING;
        }
        boolean locatingEntry = toolCalls.stream().anyMatch(toolCall ->
            ToolBatchDependencyPlanner.FIND_SERVICE_ENTRY_TOOL_NAME.equals(toolCall.name()));
        return locatingEntry ? AgentTaskStage.PROBLEM_LOCATING_ENTRY : AgentTaskStage.PROBLEM_EXECUTING_TOOL;
    }

    /** 返回工具结果阶段，知识答疑进入资料分析，问题排查进入结果验证。 */
    private AgentTaskStage afterToolStage(AgentExecutionContext context) {
        return context.getMode() == ConversationMode.KNOWLEDGE
            ? AgentTaskStage.KNOWLEDGE_ANALYZING : AgentTaskStage.PROBLEM_VALIDATING;
    }

    /** 返回模型文本阶段，避免答疑和排查共用“正在生成回答”。 */
    private AgentTaskStage generatedContentStage(AgentExecutionContext context) {
        if (context.getMode() == ConversationMode.KNOWLEDGE) {
            return AgentTaskStage.KNOWLEDGE_GENERATING;
        }
        return context.getTaskOutcome() == TaskOutcome.RESOLVED
            ? AgentTaskStage.PROBLEM_GENERATING_CONCLUSION : AgentTaskStage.PROBLEM_GENERATING_RESPONSE;
    }

    /**
     * 功能：执行一个已完成校验的工具，并保存独立的最终状态。
     * 输入：当前 Agent 上下文、已准备的工具调用和模型轮次。
     * 输出：成功、拒绝、失败或超时的统一工具结果；单个工具失败不会影响
     * 同批其他工具。
     * 执行步骤：1、拒绝不可执行的调用；2、标记工具开始执行；
     * 3、调用内部或外部工具；
     * 4、登记成功证据；5、保存最终状态并返回结果。
     */
    private ToolExecutionResult runTool(AgentExecutionContext context, PreparedToolExecution execution,
        int modelRound) {
        AssistantMessage.ToolCall toolCall = execution.toolCall();
        if (!execution.isExecutable()) {
            ToolExecutionResult rejected = ToolExecutionResult.error(toolCall.id(), toolCall.name(),
                execution.rejectionType(), false, 0).withCallDetails(toolCall.arguments(), 0);
            saveToolState(context, rejected);
            return rejected;
        }

        long startedNanos = System.nanoTime();
        ToolExecutionResult result;
        try {
            markToolRunning(context, toolCall.id());
            result = isInternalTool(toolCall.name())
                ? internalToolProvider.runToolSync(context.getTaskId(), context.getExecutorId(),
                    context.getExecutionVersion(), modelRound, execution)
                : executeExternalTool(context, execution);
            result = saveToolResult(context, execution, result);
        } catch (Throwable exception) {
            result = createToolFailure(context, toolCall, startedNanos, exception);
        }
        saveToolState(context, result);
        return result;
    }

    /**
     * 功能：在线程池中调用同步 MCP 工具，并补充实际远程调用耗时。
     * 输入：任务上下文和已完成校验的工具调用。
     * 输出：包含工具结果、原始参数和实际耗时的统一结果。
     * 执行步骤：1、记录开始时间；2、调用 MCP 工具；3、计算耗时；
     * 4、把参数和耗时写回结果。
     */
    private ToolExecutionResult executeExternalTool(AgentExecutionContext context,
        PreparedToolExecution execution) {
        long startedNanos = System.nanoTime();
        ToolExecutionResult result = mcpToolService.executeTool(context.getTaskId(), execution);
        long durationMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
        return result.withCallDetails(execution.toolCall().arguments(), durationMillis);
    }

    /**
     * 功能：为成功的外部工具结果登记证据，并把证据编号写回模型可见结果。
     * 输入：任务上下文、工具调用和工具结果。
     * 输出：内部工具原样返回；外部工具返回附带证据编号的结果。
     * 执行步骤：1、跳过内部控制工具；2、登记外部结果证据；
     * 3、返回附带证据编号的结果。
     */
    private ToolExecutionResult saveToolResult(AgentExecutionContext context, PreparedToolExecution execution,
        ToolExecutionResult result) {
        if (isInternalTool(execution.toolCall().name())) {
            return result;
        }
        List<Long> evidenceIds = evidenceRegistrationService.registerSuccessfulEvidenceSync(
            context.getTaskId(), context.getExecutorId(), context.getExecutionVersion(), result);
        return result.withEvidenceIds(evidenceIds);
    }

    /**
     * 功能：为本轮所有工具调用创建 PENDING 生命周期记录。
     * 输入：任务上下文和已完成校验的工具调用列表。
     * 输出：生命周期记录创建完成后返回；失败时阻止本轮工具执行。
     * 执行步骤：1、使用任务和执行版本关联记录；2、批量写入 PENDING 状态；
     * 3、再进入并发执行阶段。
     */
    private void createPendingExecutions(AgentExecutionContext context, List<PreparedToolExecution> executions) {
        toolExecutionLifecycleService.createPendingExecutionsSync(context.getTaskId(), context.getExecutorId(),
            context.getExecutionVersion(), executions);
    }

    /**
     * 功能：把指定工具的生命周期从 PENDING 推进到 RUNNING。
     * 输入：任务上下文和工具调用编号。
     * 输出：状态更新完成后返回；执行权失效时由上层转换为工具失败结果。
     * 执行步骤：1、按任务编号、实例编号和执行版本定位记录；2、更新为 RUNNING。
     */
    private void markToolRunning(AgentExecutionContext context, String toolCallId) {
        toolExecutionLifecycleService.markRunningSync(context.getTaskId(), context.getExecutorId(),
            context.getExecutionVersion(), toolCallId);
    }

    /**
     * 功能：保存工具最终状态，保留 PENDING、RUNNING 到最终状态的完整链路。
     * 输入：任务上下文和统一工具结果。
     * 输出：状态保存完成后返回。
     * 执行步骤：1、按工具调用编号定位记录；2、写入成功、失败、拒绝或未知状态；
     * 3、记录耗时和错误信息。
     */
    private void saveToolState(AgentExecutionContext context, ToolExecutionResult result) {
        toolExecutionLifecycleService.completeExecutionSync(context.getTaskId(), context.getExecutorId(),
            context.getExecutionVersion(), result);
    }

    /** 生成单个工具的失败终态，区分容量拒绝和执行阶段异常。 */
    private ToolExecutionResult createToolFailure(AgentExecutionContext context,
        AssistantMessage.ToolCall toolCall, long startedNanos, Throwable exception) {
        long durationMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
        ToolErrorType errorType = toolExecutionScheduler.isCapacityUnavailable(exception)
            ? ToolErrorType.EXECUTION_REJECTED : ToolErrorType.UNKNOWN;
        if (errorType == ToolErrorType.EXECUTION_REJECTED) {
            log.warn("工具调用未进入执行阶段，taskId={}，toolCallId={}，toolName={}", context.getTaskId(),
                toolCall.id(), toolCall.name());
        } else {
            log.error("工具调用发生未处理异常，taskId={}，toolCallId={}，toolName={}",
                context.getTaskId(),
                toolCall.id(), toolCall.name(), exception);
        }
        return ToolExecutionResult.error(toolCall.id(), toolCall.name(), errorType,
            errorType == ToolErrorType.EXECUTION_REJECTED, 0)
            .withCallDetails(toolCall.arguments(), durationMillis);
    }

    /**
     * 功能：追加整批工具结果，保证模型下一轮看到完整且稳定的工具消息。
     * 输入：当前上下文和本轮各工具结果。
     * 输出：工具执行摘要和一条按原始调用顺序排列的工具消息进入上下文。
     * 执行步骤：1、按模型返回位置排序；2、保存工具执行摘要；
     * 3、格式化工具消息；4、一次性回填上下文。
     */
    private void appendToolResults(AgentExecutionContext context, List<ToolResultWithPlan> results) {
        List<ToolExecutionResult> orderedResults = results.stream()
            .sorted(Comparator.comparingInt(ToolResultWithPlan::index))
            .map(ToolResultWithPlan::result).toList();
        context.addToolExecutions(orderedResults);
        List<ToolResponseMessage.ToolResponse> responses = orderedResults.stream()
            .map(result -> new ToolResponseMessage.ToolResponse(result.getToolCallId(), result.getToolName(),
                toolResultFormatter.formatForModel(result))).toList();
        context.addToolResponseMessage(ToolResponseMessage.builder().responses(responses).build());
    }

    /** 已持久化的最终原因可以恢复 RESOLVED 结束许可，避免只依赖进程内状态。 */
    private void acceptPersistedFinalReasonIfPresent(AgentExecutionContext context) {
        if (context.getMode() == ConversationMode.PROBLEM && context.getTaskOutcome() == null
            && finalReasonGateService.hasAcceptedFinalReasonSync(context.getTaskId())) {
            context.acceptTaskOutcome(TaskOutcome.RESOLVED, null);
        }
    }

    /**
     * 根据任务结果判断模型是否可以提交最终回答。
     * 执行步骤：1、知识答疑默认继续会话；2、问题排查要求已接受的任务结果；
     * 3、RESOLVED 再次检查数据库最终原因门禁；4、生成带任务结果的完成事件。
     */
    private AgentTaskEvent createFinalResponse(AgentExecutionContext context, AssistantMessage modelMessage) {
        TaskOutcome outcome = context.getMode() == ConversationMode.KNOWLEDGE
            ? TaskOutcome.CONTINUE : context.getTaskOutcome();
        if (outcome == null) {
            throw AgentException.conflict("模型尚未提交任务结果");
        }
        if (outcome == TaskOutcome.RESOLVED
            && !finalReasonGateService.hasAcceptedFinalReasonSync(context.getTaskId())) {
            throw AgentException.conflict("模型尚未提交通过证据门禁的最终原因");
        }
        return createCompletedEvent(context, modelMessage, outcome);
    }

    /** 生成完成事件，同时返回脱敏后的工具执行摘要。 */
    private AgentTaskEvent createCompletedEvent(AgentExecutionContext context, AssistantMessage modelMessage,
        TaskOutcome outcome) {
        String answer = modelMessage.getText();
        if (answer == null || answer.isBlank()) {
            throw AgentException.dependencyUnavailable("模型结束任务但没有返回最终文本");
        }
        List<ToolExecutionResponse> executions = context.getToolExecutions().stream()
            .map(this::toToolResponse).toList();
        return AgentTaskEvent.taskCompleted(context.getTaskId(), answer, context.getModelRequestCount(), executions,
            context.getRequestElapsedMillis(), outcome, context.getWaitingData());
    }

    /** 工具调用 ID 必须唯一，保证并发完成后可以准确回填模型消息。 */
    private void validateToolCallIds(List<AssistantMessage.ToolCall> toolCalls) {
        Set<String> observedIds = new HashSet<>();
        for (AssistantMessage.ToolCall toolCall : toolCalls) {
            if (toolCall.id() == null || toolCall.id().isBlank() || !observedIds.add(toolCall.id())) {
                throw AgentException.dependencyUnavailable("模型返回了缺失或重复的工具调用标识");
            }
        }
    }

    /** 向模型回填工具注册表失败，避免把底层连接异常直接暴露给模型。 */
    private void appendToolRegistryFailure(AgentExecutionContext context, Throwable exception) {
        ToolExecutionResult failure = ToolExecutionResult.error(
            "tool-registry-" + context.getModelRequestCount(), "tool_registry",
            ToolErrorType.TOOL_REGISTRY_UNAVAILABLE, true, 0);
        String structuredResult = toolResultFormatter.formatForModel(failure);
        String registryFailureMessage = "工具注册表结构化结果：" + structuredResult
            + "。当前轮禁止调用任何工具，请基于已有证据判断下一步；"
            + "信息不足时明确说明无法确认。";
        context.addSystemMessage(new SystemMessage(registryFailureMessage));
        log.warn("工具注册表不可用，已向模型回填结构化结果，taskId={}",
            context.getTaskId(), exception);
    }

    /**
     * 等待单个工具线程返回结果，并把 Future 层异常转换为独立工具结果。
     *
     * <p>执行步骤：1、等待当前工具完成；2、还原排队超时、执行异常或取消；
     * 3、保存独立失败结果后返回，保证本轮继续等待其他工具。</p>
     */
    private ToolResultWithPlan waitForTool(AgentExecutionContext context, SubmittedTool submittedTool) {
        try {
            return submittedTool.future().get();
        } catch (InterruptedException exception) {
            submittedTool.future().cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待工具执行完成时被中断", exception);
        } catch (CancellationException exception) {
            return recoverToolFuture(context, submittedTool, exception);
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            return recoverToolFuture(context, submittedTool,
                cause == null ? new IllegalStateException("工具执行失败") : cause);
        }
    }

    /** 将 Future 层异常转换为工具终态，避免异常直接穿透批次屏障。 */
    private ToolResultWithPlan recoverToolFuture(AgentExecutionContext context, SubmittedTool submittedTool,
        Throwable exception) {
        ToolExecutionResult failure = createToolFailure(context, submittedTool.execution().toolCall(),
            System.nanoTime(), exception);
        try {
            saveToolState(context, failure);
        } catch (Throwable persistException) {
            // 任务最终收尾仍会再次保存上下文结果。
            // 当前批次不能因一次补偿写入失败而中断。
            log.error("工具异常结果即时持久化失败，等待任务收尾补偿，taskId={}，toolCallId={}",
                context.getTaskId(), failure.getToolCallId(), persistException);
        }
        return new ToolResultWithPlan(submittedTool.index(), failure);
    }

    /** 把工具执行异常转换为统一的客户端摘要。 */
    private ToolExecutionResponse toToolResponse(ToolExecutionResult result) {
        return ToolExecutionResponse.builder().toolCallId(result.getToolCallId()).toolName(null)
            .displayName(ToolDisplayResolver.displayName(result.getToolName()))
            .status(result.getStatus().name()).summary(ToolDisplayResolver.summary(result))
            .durationMillis(result.getDurationMillis()).evidenceCount(result.getEvidenceIds().size())
            .success(result.isSuccess()).build();
    }

    /** 把执行异常转换成不泄露内部细节的失败事件。 */
    private AgentTaskEvent createFailedEvent(AgentExecutionContext context, Throwable exception) {
        if (exception instanceof AgentException agentException) {
            log.warn("Agent 任务执行失败: {}", agentException.getMessage(), agentException.getCause());
            return AgentTaskEvent.taskFailed(context.getTaskId(), agentException.getErrorCode().getCode(),
                agentException.getMessage(), context.getRequestElapsedMillis());
        }
        log.error("Agent 任务执行发生未处理异常", exception);
        return AgentTaskEvent.taskFailed(context.getTaskId(), "AGENT_INTERNAL_ERROR", "Agent 任务执行失败",
            context.getRequestElapsedMillis());
    }

    /** 聚合跨响应块的工具调用参数，防止流式工具参数不完整时提前执行。 */
    private static final class ToolCallAccumulator {

        private final String id;
        private final String type;
        private String name = "";
        private final StringBuilder arguments = new StringBuilder();

        private ToolCallAccumulator(String id, String type) {
            this.id = id;
            this.type = type;
        }

        private void append(AssistantMessage.ToolCall toolCall) {
            if (toolCall.name() != null && !toolCall.name().isBlank()) {
                name = toolCall.name();
            }
            if (toolCall.arguments() != null) {
                arguments.append(toolCall.arguments());
            }
        }

        private AssistantMessage.ToolCall toToolCall() {
            return new AssistantMessage.ToolCall(id, type, name, arguments.toString());
        }
    }

    /** 取消客户端已断开的主循环，避免后台继续执行无意义的模型和工具调用。 */
    private void cancelExecution(AtomicReference<Future<?>> execution) {
        Future<?> future = execution.get();
        if (future != null) {
            future.cancel(true);
        }
    }

    /** 根据工具名称判断是否由 Agent 内部证据工具处理。 */
    private boolean isInternalTool(String toolName) {
        return internalToolProvider.isInternalTool(toolName);
    }

    /** 当前模型轮次可用的不可变工具列表。 */
    private static final class ToolList {

        private final List<ToolCallback> tools;

        private ToolList(List<ToolCallback> tools) {
            this.tools = List.copyOf(tools);
        }

        private static ToolList available(List<ToolCallback> tools) {
            return new ToolList(tools);
        }

        private List<ToolCallback> tools() {
            return tools;
        }
    }

    /** 保存主循环跨模型轮次的可变状态，避免把执行控制写入业务上下文。 */
    private static final class AgentLoopState {

        private ToolList toolList;
        private boolean finalResponseOnly;
        private boolean terminalToolsOnly;
        private int modelRequestNumber = 1;
        private int taskOutcomeRetryCount;

        private AgentLoopState(ToolList toolList) {
            this.toolList = toolList;
        }

        private ToolList toolList() {
            return toolList;
        }

        private boolean finalResponseOnly() {
            return finalResponseOnly;
        }

        private boolean terminalToolsOnly() {
            return terminalToolsOnly;
        }

        private int modelRequestNumber() {
            return modelRequestNumber;
        }

        private int taskOutcomeRetryCount() {
            return taskOutcomeRetryCount;
        }

        private void retryTaskOutcome() {
            taskOutcomeRetryCount++;
            nextModelRequest();
        }

        private void nextModelRequest() {
            modelRequestNumber++;
        }

        private void useTools(ToolList availableTools) {
            toolList = availableTools;
            finalResponseOnly = false;
            terminalToolsOnly = false;
        }

        private void allowFinalResponseOnly() {
            toolList = ToolList.available(List.of());
            finalResponseOnly = true;
            terminalToolsOnly = false;
        }

        private void allowTerminalTools(ToolList terminalTools) {
            toolList = terminalTools;
            finalResponseOnly = false;
            terminalToolsOnly = true;
        }
    }

    /** 保存工具在本轮调用中的位置，供结果按模型原始顺序回填。 */
    private static final class ToolResultWithPlan {

        private final int index;
        private final ToolExecutionResult result;

        private ToolResultWithPlan(int index, ToolExecutionResult result) {
            this.index = index;
            this.result = result;
        }

        private int index() {
            return index;
        }

        private ToolExecutionResult result() {
            return result;
        }
    }

    /** 保存提交时的工具计划，Future 失败后仍能按原始调用位置生成结果。 */
    private static final class SubmittedTool {

        private final int index;
        private final PreparedToolExecution execution;
        private final Future<ToolResultWithPlan> future;

        private SubmittedTool(int index, PreparedToolExecution execution, Future<ToolResultWithPlan> future) {
            this.index = index;
            this.execution = execution;
            this.future = future;
        }

        private int index() {
            return index;
        }

        private PreparedToolExecution execution() {
            return execution;
        }

        private Future<ToolResultWithPlan> future() {
            return future;
        }
    }
}
