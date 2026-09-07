package com.aiagent.agent.core;

import com.aiagent.agent.config.properties.AppProperties.ToolExecutionProperties;
import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.llm.Llm;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;
import com.aiagent.agent.llm.model.ThinkingMode;
import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.config.task.AgentExecutionScheduler;
import com.aiagent.agent.config.tool.ToolExecutionScheduler;
import com.aiagent.agent.conversation.enums.ConversationMode;
import com.aiagent.agent.problem.service.EvidenceRegistrationService;
import com.aiagent.agent.problem.service.FinalAnswerProtocolService;
import com.aiagent.agent.problem.service.FinalReasonGateService;
import com.aiagent.agent.task.enums.TaskOutcome;
import com.aiagent.agent.task.event.AgentTaskEvent;
import com.aiagent.agent.task.event.AgentTaskStage;
import com.aiagent.agent.task.event.ToolExecutionResponse;
import com.aiagent.agent.task.service.ToolDisplayResolver;
import com.aiagent.agent.task.service.ToolExecutionLifecycleService;
import com.aiagent.agent.task.model.AnswerClaim;
import com.aiagent.agent.tool.api.ToolRuntime;
import com.aiagent.agent.tool.model.PreparedToolExecution;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolCallValidationResult;
import com.aiagent.agent.tool.model.ToolDefinition;
import com.aiagent.agent.tool.model.ToolResult;
import com.aiagent.agent.tool.model.ToolErrorType;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.service.ToolBatchDependencyPlanner;
import com.aiagent.agent.tool.service.ToolResultFormatter;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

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
    /** 首轮只保留入口定位和安全结束工具，避免模型在拿到 appId 前提前规划后续查询。 */
    private static final Set<String> FIRST_ROUND_TOOL_ALLOWLIST = Set.of(
        ToolBatchDependencyPlanner.FIND_SERVICE_ENTRY_TOOL_NAME, ToolRuntime.SUBMIT_TASK_OUTCOME);
    private static final int MAX_TASK_OUTCOME_RETRIES = 2;
    private static final int MAX_FINAL_ANSWER_RETRIES = 2;
    private static final String FINAL_ANSWER_PROTOCOL_PROMPT =
        "最终回答必须只返回 JSON 对象，不得输出 Markdown 或普通文本。格式为："
            + "{\"claims\":[{\"type\":\"FACT|CONCLUSION|LIMITATION|NEXT_STEP\","
            + "\"text\":\"断言\",\"evidenceIds\":[1]}]}。"
            + "除 LIMITATION 外每条断言至少引用一条当前问题证据；"
            + "证据不足只能使用 LIMITATION。";

    /** 深度思考只能由确定性运行结果触发，首轮入口定位永远使用 FAST。 */
    private enum ThinkingUpgradeReason {
        TASK_OUTCOME_MISSING,
        TOOL_CALL_REJECTED,
        TOOL_RESULT_INVALID,
        EVIDENCE_GATE_REJECTED,
        FINAL_ANSWER_INVALID
    }

    private final Llm llm;
    private final ToolRuntime toolRuntime;
    private final ToolCallProperties toolCallProperties;
    private final ToolExecutionProperties toolExecutionProperties;
    private final ToolExecutionScheduler toolExecutionScheduler;
    private final AgentExecutionScheduler agentExecutionScheduler;
    private final ToolExecutionLifecycleService toolExecutionLifecycleService;
    private final EvidenceRegistrationService evidenceRegistrationService;
    private final FinalAnswerProtocolService finalAnswerProtocolService;
    private final FinalReasonGateService finalReasonGateService;
    private final ToolResultFormatter toolResultFormatter;
    private final ToolBatchDependencyPlanner toolBatchDependencyPlanner;

    public AgentLoopService(Llm llm, ToolRuntime toolRuntime,
        ToolCallProperties toolCallProperties, ToolExecutionProperties toolExecutionProperties,
        ToolExecutionScheduler toolExecutionScheduler, AgentExecutionScheduler agentExecutionScheduler,
        ToolExecutionLifecycleService toolExecutionLifecycleService,
        EvidenceRegistrationService evidenceRegistrationService,
        FinalAnswerProtocolService finalAnswerProtocolService,
        FinalReasonGateService finalReasonGateService, ToolResultFormatter toolResultFormatter,
        ToolBatchDependencyPlanner toolBatchDependencyPlanner) {
        this.llm = llm;
        this.toolRuntime = toolRuntime;
        this.toolCallProperties = toolCallProperties;
        this.toolExecutionProperties = toolExecutionProperties;
        this.toolExecutionScheduler = toolExecutionScheduler;
        this.agentExecutionScheduler = agentExecutionScheduler;
        this.toolExecutionLifecycleService = toolExecutionLifecycleService;
        this.evidenceRegistrationService = evidenceRegistrationService;
        this.finalAnswerProtocolService = finalAnswerProtocolService;
        this.finalReasonGateService = finalReasonGateService;
        this.toolResultFormatter = toolResultFormatter;
        this.toolBatchDependencyPlanner = toolBatchDependencyPlanner;
    }

    /**
     * 直接执行一次 Agent 主循环，供任务执行线程调用。
     *
     * <p>执行步骤：1、发送任务开始事件；2、重复执行
     * “消息 -> 模型 -> 工具 -> 工具结果”；
     * 3、没有工具调用时发送任务完成事件并返回。这里不暴露 Mono 或 Flux，便于
     * 按普通代码阅读。
     * </p>
     */
    public void runMainLoop(AgentExecutionContext context, Consumer<AgentTaskEvent> eventConsumer) {
        runMainLoop(context, eventConsumer, () -> false);
    }

    /** 执行主循环并在每轮开始前检查停止条件，供任务取消和执行权失效场景使用。 */
    public void runMainLoop(AgentExecutionContext context, Consumer<AgentTaskEvent> eventConsumer,
        BooleanSupplier stopChecker) {
        eventConsumer.accept(AgentTaskEvent.taskStarted(context.getTaskId(), context.getConversationId(),
            context.getUserMessageId(), context.getAssistantMessageId(), initialStage(context).getDisplayText()));
        executeLoop(context, new TaskEventWriter() {
            @Override
            public void write(AgentTaskEvent event) {
                eventConsumer.accept(event);
            }

            @Override
            public boolean isStopped() {
                return stopChecker.getAsBoolean();
            }
        });
    }

    /**
     * 兼容旧测试和旧适配器的 Flux 入口，不是普通任务主线。
     *
     * <p>生产代码请从 {@link #runMainLoop} 开始阅读；这里仅把主循环包装成旧的 Flux
     * 事件流，后续可以在兼容代码清理时删除。</p>
     */
    public Flux<AgentTaskEvent> startAgentLoopReactive(AgentExecutionContext context) {
        return Flux.create(sink -> {
            sink.next(AgentTaskEvent.taskStarted(context.getTaskId(), context.getConversationId(),
                context.getUserMessageId(), context.getAssistantMessageId(), initialStage(context).getDisplayText()));
            AtomicReference<Future<?>> execution = new AtomicReference<>();
            try {
                execution.set(agentExecutionScheduler.submit(() -> {
                    try {
                        executeLoop(context, new TaskEventWriter() {
                            @Override
                            public void write(AgentTaskEvent event) {
                                if (!sink.isCancelled()) {
                                    sink.next(event);
                                }
                            }

                            @Override
                            public boolean isStopped() {
                                return sink.isCancelled();
                            }
                        });
                        if (!sink.isCancelled()) {
                            sink.complete();
                        }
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
     * Agent 最小闭环和真正的主循环，保持每轮严格遵循模型、工具、结果、下一轮模型的
     * 顺序。
     * 执行步骤：1、调用模型；2、处理无工具响应或执行完整工具批次；
     * 3、刷新下一轮可用工具；4、任务完成后关闭事件流。
     *
     * <p>为什么使用 while：每一轮都必须等待完整模型响应和整批工具结果，
     * 循环比异步递归更能表达真实执行顺序；也方便在这里叠加次数限制、证据门禁、
     * 取消和
     * 工具刷新。</p>
     *
     * <p>阅读提示：这里的 while 就是最小闭环，向下看
     * {@link #streamModelRound} 和 {@link #executeTools} 即可找到模型与工具调用。</p>
     */
    private void executeLoop(AgentExecutionContext context, TaskEventWriter sink) {
        ToolList availableTools = loadTools(context);
        AgentLoopState state = new AgentLoopState(selectFirstRoundTools(context, availableTools), context.getTaskId());
        while (!sink.isStopped()) {
            emitKnowledgeStage(context, sink, state.modelRequestNumber());
            LlmMessage modelMessage = streamModelRound(context, state.toolList().tools(), state.modelRequestNumber(), state.thinkingMode(), sink);
            context.addModelMessage(modelMessage);
            if (modelMessage.toolCalls().isEmpty()) {
                if (handleNoToolResponse(context, modelMessage, sink, state)) {
                    return;
                }
                continue;
            }
            validateToolCallPhase(modelMessage, state);
            executeTools(context, modelMessage.toolCalls(), sink, state.modelRequestNumber(), state);
            sink.write(AgentTaskEvent.stageChanged(context.getTaskId(), afterToolStage(context).getDisplayText()));
            refreshLoopState(context, state);
            state.nextModelRequest();
        }
    }

    /** 知识答疑从第二轮开始提示客户端正在整理检索结果。 */
    private void emitKnowledgeStage(AgentExecutionContext context, TaskEventWriter sink,
        int modelRequestNumber) {
        if (modelRequestNumber > 1 && context.getMode() == ConversationMode.KNOWLEDGE) {
            sink.write(AgentTaskEvent.stageChanged(context.getTaskId(),
                AgentTaskStage.KNOWLEDGE_ORGANIZING.getDisplayText()));
        }
    }

    /**
     * 处理模型未调用工具的响应。
     * 执行步骤：1、识别兼容期已持久化结论；2、确认这是最终回答；
     * 3、只发布最终文本；4、生成任务完成事件。
     */
    private boolean handleNoToolResponse(AgentExecutionContext context, LlmMessage modelMessage,
        TaskEventWriter sink, AgentLoopState state) {
        acceptPersistedFinalReasonIfPresent(context);
        if (context.getMode() == ConversationMode.PROBLEM && context.getTaskOutcome() == null) {
            if (state.taskOutcomeRetryCount() >= MAX_TASK_OUTCOME_RETRIES) {
                throw AgentException.conflict("模型未按任务结果协议选择结束方式");
            }
            state.upgradeThinking(ThinkingUpgradeReason.TASK_OUTCOME_MISSING);
            context.addSystemMessage(LlmMessage.system(TASK_OUTCOME_REQUIRED_PROMPT));
            state.retryTaskOutcome();
            return false;
        }
        try {
            sink.write(createFinalResponse(context, modelMessage));
            return true;
        } catch (AgentException exception) {
            if (context.getMode() != ConversationMode.PROBLEM
                || state.finalAnswerRetryCount() >= MAX_FINAL_ANSWER_RETRIES) {
                throw exception;
            }
            state.upgradeThinking(ThinkingUpgradeReason.FINAL_ANSWER_INVALID);
            context.addSystemMessage(LlmMessage.system(FINAL_ANSWER_PROTOCOL_PROMPT
                + "本次回答未通过校验：" + exception.getMessage()));
            state.retryFinalAnswer();
            return false;
        }
    }

    /** 校验当前模型轮次是否仍允许执行返回的工具调用。 */
    private void validateToolCallPhase(LlmMessage modelMessage, AgentLoopState state) {
        if (state.finalResponseOnly()) {
            throw AgentException.toolCallLimitExceeded(toolCallProperties.getMaxCallsPerTask());
        }
        if (state.terminalToolsOnly() && !isSingleTerminalToolCall(modelMessage.toolCalls())) {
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
            context.addSystemMessage(LlmMessage.system(KNOWLEDGE_TOOL_CALL_LIMIT_REACHED_PROMPT));
            state.allowFinalResponseOnly();
            return;
        }
        context.addSystemMessage(LlmMessage.system(TOOL_CALL_LIMIT_REACHED_PROMPT));
        state.allowTerminalTools(ToolList.available(toolRuntime.listTerminalTools()));
    }

    /**
     * 功能：消费一轮模型增量，并组装成下一轮工具判断所需的完整助手消息。
     * 输入：任务上下文、工具列表和模型轮次。
     * 输出：包含完整文本和完整工具调用参数的助手消息。
     * 执行步骤：1、在模型专用执行线程订阅流；2、暂存文本和工具调用；
     * 3、逐块发布模型文本；4、等待本轮流结束并组装完整助手消息。
     */
    private LlmMessage streamModelRound(AgentExecutionContext context, List<ToolDefinition> tools,
        int modelRequestNumber, ThinkingMode thinkingMode, TaskEventWriter sink) {
        StringBuilder content = new StringBuilder();
        AtomicReference<List<ToolCall>> toolCalls = new AtomicReference<>(List.of());
        AtomicInteger chunkCount = new AtomicInteger();
        AtomicLong firstTextNanos = new AtomicLong(-1);
        AtomicLong lastChunkNanos = new AtomicLong(-1);
        long startedNanos = System.nanoTime();
        LlmRequest request = new LlmRequest(context.getMessages(), tools, thinkingMode);
        log.info("模型轮次开始，taskId={}，modelRequestNumber={}，thinkingMode={}，messageCount={}，"
                + "toolCount={}",
            context.getTaskId(), modelRequestNumber, thinkingMode, request.messages().size(), request.tools().size());
        llm.stream(context.getTaskId(), modelRequestNumber, request)
            .doOnNext(chunk -> {
                chunkCount.incrementAndGet();
                lastChunkNanos.set(System.nanoTime());
                if (chunk.text() != null && !chunk.text().isEmpty()) {
                    firstTextNanos.compareAndSet(-1, System.nanoTime());
                    content.append(chunk.text());
                    emitModelText(context, chunk.text(), sink);
                }
                if (chunk.completed()) {
                    toolCalls.set(chunk.toolCalls());
                }
            })
            .doOnError(exception -> log.error(
                "模型轮次异常，taskId={}，modelRequestNumber={}，elapsedMs={}，chunkCount={}，"
                    + "lastChunkGapMs={}，exceptionType={}",
                context.getTaskId(), modelRequestNumber, elapsedMillis(startedNanos), chunkCount.get(),
                gapMillis(lastChunkNanos), exception.getClass().getSimpleName(), exception))
            .blockLast();
        log.info("模型轮次完成，taskId={}，modelRequestNumber={}，elapsedMs={}，firstTextMs={}，"
                + "chunkCount={}，toolCallCount={}",
            context.getTaskId(), modelRequestNumber, elapsedMillis(startedNanos),
            elapsedSince(startedNanos, firstTextNanos), chunkCount.get(), toolCalls.get().size());
        if (!toolCalls.get().isEmpty()) {
            return LlmMessage.assistant(content.toString(), toolCalls.get());
        }
        return LlmMessage.assistant(content.toString(), List.of());
    }

    /** 计算模型轮次已耗时；统一使用单调时钟，避免系统时间校准造成负数。 */
    private long elapsedMillis(long startedNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
    }

    /** 计算首个文本或最近分片相对轮次开始的耗时；没有对应分片时返回 -1。 */
    private long elapsedSince(long startedNanos, AtomicLong eventNanos) {
        long event = eventNanos.get();
        return event < 0 ? -1 : TimeUnit.NANOSECONDS.toMillis(event - startedNanos);
    }

    /** 计算最近模型分片距异常时的空闲时长，用于识别上游流停滞。 */
    private long gapMillis(AtomicLong lastChunkNanos) {
        long lastChunk = lastChunkNanos.get();
        return lastChunk < 0 ? -1 : TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - lastChunk);
    }

    /**
     * 功能：读取本轮模型可以使用的工具，并准备工具注册表不可用时的降级状态。
     * 输入：当前 Agent 上下文，用于确定对话模式和任务编号。
     * 输出：工具列表；工具注册表异常时返回空列表并标记为不可用。
     * 执行步骤：1、检查模型配置；2、读取外部工具；
     * 3、按对话模式合并内部工具；4、异常时回填结构化提示。
     */
    private ToolList loadTools(AgentExecutionContext context) {
        llm.checkConfigured();
        List<ToolDefinition> internalTools = context.getMode() == ConversationMode.PROBLEM ? toolRuntime.listInternalTools() : List.of();
        try {
            List<ToolDefinition> externalTools = toolRuntime.listExternalTools();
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
     * 收窄问题排查首轮工具，保留缺少排查条件时的安全结束出口。
     *
     * <p>执行步骤：1、只处理问题排查模式；2、从完整目录筛选入口和结束工具；
     * 3、入口工具不存在时回退完整目录，避免工具注册异常造成假性死循环。</p>
     */
    private ToolList selectFirstRoundTools(AgentExecutionContext context, ToolList availableTools) {
        if (context.getMode() != ConversationMode.PROBLEM) {
            return availableTools;
        }
        List<ToolDefinition> firstRoundTools = availableTools.tools().stream()
            .filter(tool -> FIRST_ROUND_TOOL_ALLOWLIST.contains(tool.name())).toList();
        boolean hasEntryTool = firstRoundTools.stream().anyMatch(tool ->
            ToolBatchDependencyPlanner.FIND_SERVICE_ENTRY_TOOL_NAME.equals(tool.name()));
        if (!hasEntryTool) {
            log.warn("首轮入口工具不可用，保留完整工具目录，taskId={}，toolCount={}",
                context.getTaskId(), availableTools.tools().size());
            return availableTools;
        }
        log.info("首轮工具集已收窄，taskId={}，originalToolCount={}，firstRoundToolCount={}",
            context.getTaskId(), availableTools.tools().size(), firstRoundTools.size());
        return ToolList.available(firstRoundTools);
    }

    /**
     * 知识答疑只选择明确授权的知识检索工具，避免新增外部工具后意外扩大模型权限。
     * 执行步骤：1、读取 MCP 工具名称；2、按知识模式白名单过滤；
     * 3、返回不可修改的工具列表。
     */
    private List<ToolDefinition> selectKnowledgeTools(List<ToolDefinition> tools) {
        return tools.stream().filter(tool -> KNOWLEDGE_TOOL_ALLOWLIST.contains(tool.name())).toList();
    }

    /**
     * 功能：合并外部工具和内部证据工具，并保证工具名称唯一。
     * 输入：外部工具列表和内部工具列表。
     * 输出：按外部工具在前、内部工具在后的只读工具列表；重名时返回异常。
     * 执行步骤：1、记录外部工具名称；2、检查内部工具是否重名；
     * 3、生成不可修改的合并列表。
     */
    private List<ToolDefinition> mergeTools(List<ToolDefinition> externalTools, List<ToolDefinition> internalTools) {
        Set<String> names = new HashSet<>();
        externalTools.forEach(tool -> names.add(tool.name()));
        for (ToolDefinition tool : internalTools) {
            if (!names.add(tool.name())) {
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
    private void emitModelText(AgentExecutionContext context, String text, TaskEventWriter sink) {
        if (text == null || text.isBlank()) {
            return;
        }
        // 问题模式的模型文本必须先通过结构化回答协议，避免未校验内容先展示给用户。
        if (context.getMode() == ConversationMode.PROBLEM) {
            return;
        }
        if (context.markFirstContentOutput()) {
            log.info("Agent 接口首字耗时，taskId={}，elapsedMs={}", context.getTaskId(),
                context.getRequestElapsedMillis());
        }
        sink.write(AgentTaskEvent.contentDelta(context.getTaskId(), text,
            generatedContentStage(context).getDisplayText()));
    }

    /**
     * 执行一轮模型返回的全部工具调用，并在批次屏障完成后统一回填消息。
     *
     * <p>执行步骤：1、校验调用标识和参数；2、创建 PENDING 记录；3、按并发上限执行；
     * 4、等待本轮全部工具终态；5、按模型原始顺序追加工具结果。</p>
     */
    private void executeTools(AgentExecutionContext context, List<ToolCall> toolCalls,
        TaskEventWriter sink, int modelRound, AgentLoopState state) {
        validateToolCallIds(toolCalls);
        List<ToolCallValidationResult> decisions = isSingleTerminalToolCall(toolCalls)
            ? List.of(ToolCallValidationResult.allowed(toolCalls.get(0)))
            : context.evaluateToolCalls(toolCalls);
        if (context.getMode() == ConversationMode.PROBLEM) {
            decisions = toolBatchDependencyPlanner.plan(decisions);
        }
        upgradeThinkingIfNeeded(state, decisions);
        List<PreparedToolExecution> prepared = toolRuntime.prepareExecutions(decisions);
        createPendingExecutions(context, prepared);
        sink.write(AgentTaskEvent.stageChanged(context.getTaskId(), toolStage(context, toolCalls).getDisplayText()));
        List<ToolResultWithPlan> results = executePreparedTools(context, prepared, toolCalls, sink, modelRound);
        appendToolResults(context, results);
        applyAcceptedTaskOutcome(context, results);
        upgradeThinkingForResults(state, results);
    }

    /** 只因模型决策质量问题升级思考，避免网络故障和下游限流把每轮都推入慢模式。 */
    private void upgradeThinkingIfNeeded(AgentLoopState state, List<ToolCallValidationResult> decisions) {
        boolean rejectedCall = decisions.stream().anyMatch(decision -> !decision.isAllowed()
            && isThinkingUpgradeError(decision.rejectionType()));
        if (rejectedCall) {
            state.upgradeThinking(ThinkingUpgradeReason.TOOL_CALL_REJECTED);
        }
    }

    /** 工具结果回填后识别参数、结果和证据门禁问题，供下一轮使用深度思考。 */
    private void upgradeThinkingForResults(AgentLoopState state, List<ToolResultWithPlan> results) {
        for (ToolResultWithPlan plannedResult : results) {
            ToolExecutionResult result = plannedResult.result();
            if (isEvidenceGateRejected(result)) {
                state.upgradeThinking(ThinkingUpgradeReason.EVIDENCE_GATE_REJECTED);
                return;
            }
            if (isThinkingUpgradeError(result.getErrorType())) {
                state.upgradeThinking(ThinkingUpgradeReason.TOOL_RESULT_INVALID);
                return;
            }
        }
    }

    /** 只把可由模型修正的协议问题列为升级信号，隔离网络和容量类故障。 */
    private boolean isThinkingUpgradeError(ToolErrorType errorType) {
        return errorType == ToolErrorType.INVALID_ARGUMENTS
            || errorType == ToolErrorType.REPEATED_CALL_LIMIT_EXCEEDED
            || errorType == ToolErrorType.INVALID_RESULT
            || errorType == ToolErrorType.EMPTY_RESULT;
    }

    /** 识别最终原因工具未通过证据门禁的明确结果。 */
    private boolean isEvidenceGateRejected(ToolExecutionResult result) {
        return ToolRuntime.RECORD_FINAL_REASON.equals(result.getToolName())
            && result.isSuccess() && result.getResult() != null
            && !result.getResult().path("accepted").asBoolean(false);
    }

    /** 按任务并发上限分批执行工具，并等待每批全部进入终态。 */
    private List<ToolResultWithPlan> executePreparedTools(AgentExecutionContext context,
        List<PreparedToolExecution> prepared, List<ToolCall> toolCalls,
        TaskEventWriter sink, int modelRound) {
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
        List<ToolCall> toolCalls, int start, int end, TaskEventWriter sink,
        int modelRound, List<ToolResultWithPlan> results) {
        List<SubmittedTool> submittedTools = new ArrayList<>();
        for (int index = start; index < end; index++) {
            PreparedToolExecution execution = prepared.get(index);
            int toolIndex = index;
            sink.write(AgentTaskEvent.toolCallStarted(context.getTaskId(), execution.toolCall().id(),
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
                sink.write(AgentTaskEvent.toolCallCompleted(context.getTaskId(), toToolResponse(rejected)));
            }
        }
        for (SubmittedTool submittedTool : submittedTools) {
            ToolResultWithPlan result = waitForTool(context, submittedTool);
            results.add(result);
            sink.write(AgentTaskEvent.toolCallCompleted(context.getTaskId(), toToolResponse(result.result())));
        }
    }

    /** 结束工具不占用外部查询预算，保证查询次数耗尽后仍能安全收敛任务。 */
    private boolean isSingleTerminalToolCall(List<ToolCall> toolCalls) {
        return toolCalls.size() == 1 && isTerminalTool(toolCalls.get(0).name());
    }

    /** 识别会为当前任务生成结束许可的内部工具。 */
    private boolean isTerminalTool(String toolName) {
        return ToolRuntime.RECORD_FINAL_REASON.equals(toolName)
            || ToolRuntime.SUBMIT_TASK_OUTCOME.equals(toolName);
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
            if (ToolRuntime.RECORD_FINAL_REASON.equals(result.getToolName())) {
                context.acceptTaskOutcome(TaskOutcome.RESOLVED, null);
                continue;
            }
            if (!ToolRuntime.SUBMIT_TASK_OUTCOME.equals(result.getToolName())) {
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
        List<ToolCall> toolCalls) {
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
        ToolCall toolCall = execution.toolCall();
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
            result = toolRuntime.execute(context.getTaskId(), context.getExecutorId(),
                context.getExecutionVersion(), modelRound, execution);
            result = saveToolResult(context, execution, result);
        } catch (Throwable exception) {
            result = createToolFailure(context, toolCall, startedNanos, exception);
        }
        saveToolState(context, result);
        return result;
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
        List<Long> evidenceIds = evidenceRegistrationService.registerSuccessfulEvidence(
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
        toolExecutionLifecycleService.createPendingExecutions(context.getTaskId(), context.getExecutorId(),
            context.getExecutionVersion(), executions);
    }

    /**
     * 功能：把指定工具的生命周期从 PENDING 推进到 RUNNING。
     * 输入：任务上下文和工具调用编号。
     * 输出：状态更新完成后返回；执行权失效时由上层转换为工具失败结果。
     * 执行步骤：1、按任务编号、实例编号和执行版本定位记录；2、更新为 RUNNING。
     */
    private void markToolRunning(AgentExecutionContext context, String toolCallId) {
        toolExecutionLifecycleService.markRunning(context.getTaskId(), context.getExecutorId(),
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
        toolExecutionLifecycleService.completeExecution(context.getTaskId(), context.getExecutorId(),
            context.getExecutionVersion(), result);
    }

    /** 生成单个工具的失败终态，区分容量拒绝和执行阶段异常。 */
    private ToolExecutionResult createToolFailure(AgentExecutionContext context,
        ToolCall toolCall, long startedNanos, Throwable exception) {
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
        List<ToolResult> responses = orderedResults.stream()
            .map(result -> new ToolResult(result.getToolCallId(), result.getToolName(),
                toolResultFormatter.formatForModel(result))).toList();
        context.addToolResponseMessage(responses);
    }

    /** 已持久化的最终原因可以恢复 RESOLVED 结束许可，避免只依赖进程内状态。 */
    private void acceptPersistedFinalReasonIfPresent(AgentExecutionContext context) {
        if (context.getMode() == ConversationMode.PROBLEM && context.getTaskOutcome() == null
            && finalReasonGateService.hasAcceptedFinalReason(context.getTaskId())) {
            context.acceptTaskOutcome(TaskOutcome.RESOLVED, null);
        }
    }

    /**
     * 根据任务结果判断模型是否可以提交最终回答。
     * 执行步骤：1、知识答疑默认继续会话；2、问题排查要求已接受的任务结果；
     * 3、RESOLVED 再次检查数据库最终原因门禁；4、生成带任务结果的完成事件。
     */
    private AgentTaskEvent createFinalResponse(AgentExecutionContext context, LlmMessage modelMessage) {
        TaskOutcome outcome = context.getMode() == ConversationMode.KNOWLEDGE
            ? TaskOutcome.CONTINUE : context.getTaskOutcome();
        if (outcome == null) {
            throw AgentException.conflict("模型尚未提交任务结果");
        }
        if (outcome == TaskOutcome.RESOLVED
            && !finalReasonGateService.hasAcceptedFinalReason(context.getTaskId())) {
            throw AgentException.conflict("模型尚未提交通过证据门禁的最终原因");
        }
        if (context.getMode() == ConversationMode.PROBLEM) {
            FinalAnswerProtocolService.ValidatedAnswer answer = finalAnswerProtocolService.validate(
                context.getTaskId(), context.getProblemId(), outcome, modelMessage.content());
            return createCompletedEvent(context, answer.content(), outcome, answer.claims());
        }
        return createCompletedEvent(context, modelMessage.content(), outcome, List.of());
    }

    /** 生成完成事件，同时返回脱敏后的工具执行摘要。 */
    private AgentTaskEvent createCompletedEvent(AgentExecutionContext context, String answer,
        TaskOutcome outcome, List<AnswerClaim> answerClaims) {
        if (answer == null || answer.isBlank()) {
            throw AgentException.dependencyUnavailable("模型结束任务但没有返回最终文本");
        }
        List<ToolExecutionResponse> executions = context.getToolExecutions().stream()
            .map(this::toToolResponse).toList();
        return AgentTaskEvent.taskCompleted(context.getTaskId(), answer, context.getModelRequestCount(), executions,
            context.getRequestElapsedMillis(), outcome, context.getWaitingData(), answerClaims);
    }

    /** 工具调用 ID 必须唯一，保证并发完成后可以准确回填模型消息。 */
    private void validateToolCallIds(List<ToolCall> toolCalls) {
        Set<String> observedIds = new HashSet<>();
        for (ToolCall toolCall : toolCalls) {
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
        context.addSystemMessage(LlmMessage.system(registryFailureMessage));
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

    /** Agent 事件输出接口，核心循环只负责写事件和检查停止条件。 */
    private interface TaskEventWriter {

        void write(AgentTaskEvent event);

        boolean isStopped();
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
        return toolRuntime.isInternalTool(toolName);
    }

    /** 当前模型轮次可用的不可变工具列表。 */
    private static final class ToolList {

        private final List<ToolDefinition> tools;

        private ToolList(List<ToolDefinition> tools) {
            this.tools = List.copyOf(tools);
        }

        private static ToolList available(List<ToolDefinition> tools) {
            return new ToolList(tools);
        }

        private List<ToolDefinition> tools() {
            return tools;
        }
    }

    /** 保存主循环跨模型轮次的可变状态，避免把执行控制写入业务上下文。 */
    private static final class AgentLoopState {

        private ToolList toolList;
        private final String taskId;
        private boolean finalResponseOnly;
        private boolean terminalToolsOnly;
        private int modelRequestNumber = 1;
        private int taskOutcomeRetryCount;
        private int finalAnswerRetryCount;
        private ThinkingMode thinkingMode = ThinkingMode.FAST;

        private AgentLoopState(ToolList toolList, String taskId) {
            this.toolList = toolList;
            this.taskId = taskId;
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

        private int finalAnswerRetryCount() {
            return finalAnswerRetryCount;
        }

        private ThinkingMode thinkingMode() {
            return thinkingMode;
        }

        /** 只允许从 FAST 单向升级到 DEEP，避免状态来回切换造成不可预测的请求耗时。 */
        private void upgradeThinking(ThinkingUpgradeReason reason) {
            if (thinkingMode == ThinkingMode.FAST) {
                thinkingMode = ThinkingMode.DEEP;
                log.info("模型思考模式升级，taskId={}，mode=DEEP，reason={}", taskId, reason);
            }
        }

        private void retryTaskOutcome() {
            taskOutcomeRetryCount++;
            nextModelRequest();
        }

        private void retryFinalAnswer() {
            finalAnswerRetryCount++;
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
