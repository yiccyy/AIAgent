package com.aiagent.agent.context;

import com.aiagent.agent.config.properties.AppProperties.ConversationProperties;
import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.conversation.cache.ConversationCacheData;
import com.aiagent.agent.conversation.cache.ConversationCacheMessage;
import com.aiagent.agent.conversation.entity.ConversationMessageEntity;
import com.aiagent.agent.conversation.entity.ConversationEventEntity;
import com.aiagent.agent.conversation.entity.ConversationSummaryEntity;
import com.aiagent.agent.conversation.enums.ConversationMode;
import com.aiagent.agent.conversation.enums.MessageRole;
import com.aiagent.agent.conversation.model.ConversationSummaryResult;
import com.aiagent.agent.conversation.service.ConversationCacheService;
import com.aiagent.agent.conversation.service.ConversationQueryService;
import com.aiagent.agent.conversation.service.ConversationSummaryService;
import com.aiagent.agent.conversation.service.ToolSummaryCodec;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.task.model.TaskStartResult;
import com.aiagent.agent.tool.model.ToolCallLimitTracker;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolResult;
import com.aiagent.agent.tool.service.ToolCallComparisonKeyGenerator;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import com.aiagent.agent.conversation.cache.ProblemContextData;
import reactor.core.publisher.Mono;

/**
 * 根据系统提示词、会话摘要、最近成功消息和当前问题构建模型上下文。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AgentExecutionContextBuilder {

    private static final String SUMMARY_PREFIX = "历史会话摘要，仅描述用户与助手交流内容：\n";
    private static final DateTimeFormatter RUNTIME_TIME_FORMATTER =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss XXX");

    private final ConversationCacheService conversationCacheService;
    private final ConversationQueryService conversationQueryService;
    private final ConversationSummaryService summaryService;
    private final ConversationProperties conversationProperties;
    private final ToolCallProperties toolCallProperties;
    private final ToolCallComparisonKeyGenerator comparisonKeyGenerator;
    private final ContextTokenEstimator tokenEstimator;
    private final ToolSummaryCodec toolSummaryCodec;
    private final Clock clock;

    private ProblemContextService problemContextService;
    private com.aiagent.agent.observability.management.RuntimeObservationRecorder observationRecorder;

    /** 装配可关闭的阶段采集，不保存构建出的消息正文。 */
    @Autowired(required = false)
    public void setObservationRecorder(
        com.aiagent.agent.observability.management.RuntimeObservationRecorder recorder) {
        this.observationRecorder = recorder;
    }

    /** 问题排查使用完整压缩历史，知识答疑继续使用原有会话摘要。 */
    @Autowired
    public void setProblemContextService(ProblemContextService service) {
        this.problemContextService = service;
    }

    /** 为模型请求构建可信且不超限的上下文，优先复用缓存并在必要时回源和摘要。 */
    public Mono<AgentExecutionContext> buildContextReactive(UserRequestContext userContext,
        TaskStartResult taskStartResult) {
        return Mono.defer(() -> {
            var stage = startPreparation(taskStartResult);
            // defer同时覆盖构建数据源时的同步异常，避免阶段永久停留RUNNING。
            return Mono.defer(() -> buildContextSourceReactive(userContext, taskStartResult))
                .doOnSuccess(ignored -> recordPreparation(stage, "SUCCEEDED", null))
                .doOnError(error -> recordPreparation(stage, failureStatus(error), preparationError(error)))
                .doOnCancel(() -> recordPreparation(stage, "CANCELLED", "CANCELLED"));
        });
    }

    /** 响应式入口沿用同样的数据来源选择，不为采集重复读取历史或调用摘要。 */
    private Mono<AgentExecutionContext> buildContextSourceReactive(UserRequestContext userContext,
        TaskStartResult taskStartResult) {
        if (usesProblemHistory(taskStartResult)) {
            return problemContextService.loadReactive(userContext, taskStartResult.task())
                .map(data -> createProblemContext(userContext, taskStartResult, data));
        }
        String conversationId = taskStartResult.task().getConversationId();
        // 起点：读取 Redis 会话缓存；换源：缓存可用继续使用，否则从 MySQL 重新读取。
        Mono<ConversationCacheData> cacheData = conversationCacheService
            .loadRecentMessagesReactive(userContext, conversationId);
        return cacheData.flatMap(data -> chooseContextSourceReactive(userContext, taskStartResult, data));
    }

    /**
     * 构建一次 Agent 上下文，供普通任务执行主线调用。
     *
     * <p>缓存、数据库和摘要仍由各自适配器负责异步资源隔离；
     * 这里把它们收敛成一个普通返回值，让任务主线只关注“准备 messages”。</p>
     */
    public AgentExecutionContext buildContext(UserRequestContext userContext,
        TaskStartResult taskStartResult) {
        var stage = startPreparation(taskStartResult);
        try {
            AgentExecutionContext result = buildContextInternal(userContext, taskStartResult);
            recordPreparation(stage, "SUCCEEDED", null);
            return result;
        } catch (RuntimeException exception) {
            recordPreparation(stage, failureStatus(exception), preparationError(exception));
            throw exception;
        }
    }

    /** 1、恢复问题历史或缓存；2、必要时读取数据库；3、返回可信上下文。 */
    private AgentExecutionContext buildContextInternal(UserRequestContext userContext,
        TaskStartResult taskStartResult) {
        if (usesProblemHistory(taskStartResult)) {
            return createProblemContext(userContext, taskStartResult,
                problemContextService.load(userContext, taskStartResult.task()));
        }
        ConversationCacheData cacheData = conversationCacheService.loadRecentMessages(userContext,
            taskStartResult.task().getConversationId());
        if (resolveMode(taskStartResult) == ConversationMode.KNOWLEDGE && canUseCachedConversation(cacheData)) {
            List<ConversationMessageEntity> history = selectCachedHistory(cacheData, taskStartResult);
            String summary = scopedSummary(taskStartResult, cacheData.summary());
            String toolSummary = scopedToolSummary(taskStartResult, cacheData.toolSummary());
            if (fitsContextLimit(taskStartResult, summary, toolSummary, history)) {
                return createExecutionContext(taskStartResult, summary, toolSummary, history);
            }
        }
        return buildContextFromDatabase(userContext, taskStartResult);
    }

    /** 阶段进入时保存稳定节点，使进行中的准备过程也能被观测。 */
    private com.aiagent.agent.observability.management.ObservedStage startPreparation(TaskStartResult task) {
        return observationRecorder == null ? null
            : observationRecorder.startStage(task.task().getId(), "CONTEXT_PREPARE", null);
    }

    /** 准备的完成、失败与取消更新同一节点，不重新创建结束记录。 */
    private void recordPreparation(com.aiagent.agent.observability.management.ObservedStage stage,
        String status, String errorClass) {
        if (observationRecorder != null) {
            observationRecorder.finishStage(stage, status, errorClass);
        }
    }

    /** 取消属于独立终态，不能混入普通依赖失败。 */
    private String failureStatus(Throwable error) {
        return error instanceof java.util.concurrent.CancellationException ? "CANCELLED" : "FAILED";
    }

    /** 错误仅保留白名单分类，不把原始异常消息写入管理元数据。 */
    private String preparationError(Throwable error) {
        if (error instanceof java.util.concurrent.CancellationException) {
            return "CANCELLED";
        }
        return error instanceof java.util.concurrent.TimeoutException ? "TIMEOUT" : "CONTEXT_PREPARATION_FAILED";
    }

    /** 独立测试保留旧构造方式，生产装配后问题模式统一走压缩历史入口。 */
    private boolean usesProblemHistory(TaskStartResult task) {
        return problemContextService != null && resolveMode(task) == ConversationMode.PROBLEM;
    }

    /** 1、恢复完整历史；2、重新注入系统提示和时间；3、当前用户事件只使用一次。 */
    private AgentExecutionContext createProblemContext(UserRequestContext user, TaskStartResult task,
        ProblemContextData data) {
        List<LlmMessage> messages = new ArrayList<>();
        messages.add(LlmMessage.system(task.task().getSystemPromptContent()));
        messages.addAll(problemContextService.messages(data));
        int runtimeIndex = messages.size();
        if (runtimeIndex > 1 && messages.get(runtimeIndex - 1).role() == LlmMessage.Role.USER) {
            runtimeIndex--;
        }
        messages.add(runtimeIndex, LlmMessage.system(buildRuntimeContext()));
        AgentExecutionContext context = createExecutionContext(task, null, null, List.of());
        context.acceptCompressedHistory(messages);
        context.initializeToolSummary(data.getContext().getToolSummary());
        context.initializeHistory(user, data.getContext().getVersion(), data.getLastSequence());
        return context;
    }

    /** 从 MySQL 读取完整历史，必要时生成摘要，再构建最终 messages。 */
    private AgentExecutionContext buildContextFromDatabase(UserRequestContext userContext,
        TaskStartResult taskStartResult) {
        String conversationId = taskStartResult.task().getConversationId();
        List<ConversationMessageEntity> allMessages = conversationQueryService.listAllMessages(conversationId);
        List<ConversationEventEntity> events = conversationQueryService.listAllEvents(conversationId);
        List<ConversationMessageEntity> eventMessages = events.stream().map(this::toMessageEntity).toList();
        List<ConversationMessageEntity> contextMessages = eventMessages.isEmpty() ? allMessages : eventMessages;
        ConversationSummaryEntity latestSummary = conversationQueryService.findLatestSummary(conversationId)
            .orElse(null);
        List<ConversationMessageEntity> cacheMessages = contextMessages.stream()
            .filter(this::canUseDatabaseMessage).toList();
        try {
            rebuildConversationCache(userContext, conversationId, cacheMessages, latestSummary);
        } catch (RuntimeException exception) {
            log.warn("会话缓存修复失败，将继续使用 MySQL 上下文，conversationId={}",
                conversationId, exception);
        }
        List<ConversationMessageEntity> eligible = selectMessagesAfterSummary(contextMessages, latestSummary,
            taskStartResult);
        String summary = scopedSummary(taskStartResult, latestSummary == null ? null : latestSummary.getContent());
        String toolSummary = scopedToolSummary(taskStartResult,
            latestSummary == null ? null : latestSummary.getToolSummary());
        if (fitsContextLimit(taskStartResult, summary, toolSummary, eligible)) {
            return createExecutionContext(taskStartResult, summary, toolSummary, eligible);
        }
        if (resolveMode(taskStartResult) == ConversationMode.PROBLEM) {
            // 问题模式必须把完整事实交给统一上下文管理器分层压缩，
            // 不能在恢复阶段直接拒绝，否则跨任务排查无法继续。
            return createExecutionContext(taskStartResult, summary, toolSummary, eligible);
        }
        ConversationSummaryResult result = summaryService.summarizeForContext(conversationId, allMessages,
            latestSummary, taskStartResult.task().getSystemPromptContent(), taskStartResult.userMessage().getContent());
        conversationCacheService.updateSummary(userContext, conversationId, result.summary(),
            result.toolSummary(), result.lastSummarizedSequence());
        return createExecutionContext(taskStartResult, result.summary(), result.toolSummary(), result.recentMessages());
    }

    /** 重建缓存；Redis 故障交给上层决定是否继续使用数据库。 */
    private void rebuildConversationCache(UserRequestContext userContext, String conversationId,
        List<ConversationMessageEntity> messages, ConversationSummaryEntity summary) {
        List<ConversationCacheMessage> cachedMessages = messages.stream()
            .map(ConversationCacheMessage::from).toList();
        String content = summary == null ? null : summary.getContent();
        String toolSummary = summary == null ? null : summary.getToolSummary();
        long lastSequence = summary == null ? 0 : summary.getLastSummarizedSequence();
        if (toolSummary == null || toolSummary.isBlank()) {
            conversationCacheService.rebuildCache(userContext, conversationId, cachedMessages, content, lastSequence);
        } else {
            conversationCacheService.rebuildCache(userContext, conversationId, cachedMessages, content, toolSummary,
                lastSequence);
        }
    }

    /** 判断缓存是否可直接使用，并把缓存数据换成最终模型上下文。 */
    private Mono<AgentExecutionContext> chooseContextSourceReactive(UserRequestContext userContext,
        TaskStartResult taskStartResult,
        ConversationCacheData cacheData) {
        return resolveMode(taskStartResult) == ConversationMode.KNOWLEDGE && canUseCachedConversation(cacheData)
            ? buildFromCacheReactive(taskStartResult, cacheData)
            : buildFromDatabaseReactive(userContext, taskStartResult);
    }

    /** 判断 Redis 缓存是否足够完整，可以直接作为本轮模型上下文来源。 */
    private boolean canUseCachedConversation(ConversationCacheData cacheData) {
        if (!cacheData.cacheValid() || cacheData.messages().isEmpty()) {
            return false;
        }
        return cacheData.summary() != null || cacheData.toolSummary() != null
            || cacheData.userMessageCount() <= conversationProperties.getRecentMessageRounds();
    }

    /** 从缓存构建上下文，并在缓存内容不完整或超限时切换到数据库路径。 */
    private Mono<AgentExecutionContext> buildFromCacheReactive(TaskStartResult taskStartResult,
        ConversationCacheData cacheData) {
        // Redis 命中时，短期会话记忆由 Hash.summary、Hash.tool_summary 加上 List 最近轮次组成；
        // 当前 history 已由缓存服务按轮次截取，summary 则在 createExecutionContext 中拼接。
        // 条件判断：只保留完成、允许进入上下文且没有被摘要覆盖的缓存消息。
        List<ConversationMessageEntity> history = selectCachedHistory(cacheData, taskStartResult);
        String summary = scopedSummary(taskStartResult, cacheData.summary());
        String toolSummary = scopedToolSummary(taskStartResult, cacheData.toolSummary());
        if (!fitsContextLimit(taskStartResult, summary, toolSummary, history)) {
            UserRequestContext userContext = new UserRequestContext(taskStartResult.task().getTenantId(),
                taskStartResult.task().getUserId());
            return buildFromDatabaseReactive(userContext, taskStartResult);
        }
        return Mono.just(createExecutionContext(taskStartResult, summary, toolSummary, history));
    }

    /** 从缓存消息中筛选本轮可以交给模型的历史内容，并转换为数据库消息结构。 */
    private List<ConversationMessageEntity> selectCachedHistory(ConversationCacheData cacheData,
        TaskStartResult taskStartResult) {
        return cacheData.messages().stream()
            .filter(this::canUseCachedMessage)
            .filter(message -> matchesProblem(message.problemId(), taskStartResult))
            .filter(message -> !isCurrentUserMessage(message, taskStartResult))
            // 事件序号与旧消息序号是两套空间；事件缓存暂不使用旧摘要边界截断。
            .filter(message -> message.eventType() != null
                || message.sequenceNo() > summarySequence(cacheData.lastSummarizedSequence(), taskStartResult))
            .map(this::toMessageEntity)
            .toList();
    }

    /** 从数据库恢复可信会话上下文，并在修复缓存和生成摘要时明确消息范围。 */
    private Mono<AgentExecutionContext> buildFromDatabaseReactive(UserRequestContext userContext,
        TaskStartResult taskStartResult) {
        String conversationId = taskStartResult.task().getConversationId();
        Mono<List<ConversationMessageEntity>> messages = conversationQueryService
            .listAllMessagesReactive(conversationId);
        Mono<Optional<ConversationSummaryEntity>> summary = conversationQueryService
            .findLatestSummaryReactive(conversationId);
        Mono<List<ConversationEventEntity>> events = conversationQueryService.listAllEventsReactive(conversationId);
        // 兼容旧查询适配器未提供事件读取能力的场景，空事件自动回退普通消息历史。
        if (events == null) {
            events = Mono.just(List.of());
        }
        // 两个起点：同时查完整消息和最新摘要；换源：合并后修复缓存，再构建上下文。
        Mono<AgentExecutionContext> context = Mono.zip(messages, summary, events).flatMap(tuple -> {
            List<ConversationMessageEntity> allMessages = tuple.getT1();
            ConversationSummaryEntity latestSummary = tuple.getT2().orElse(null);
            List<ConversationMessageEntity> eventMessages = tuple.getT3().stream()
                .map(this::toMessageEntity).toList();
            List<ConversationMessageEntity> contextMessages = eventMessages.isEmpty() ? allMessages : eventMessages;
            List<ConversationMessageEntity> cacheMessages = contextMessages.stream()
                .filter(this::canUseDatabaseMessage).toList();
            return rebuildConversationCacheReactive(userContext, conversationId, cacheMessages, latestSummary)
                .timeout(conversationProperties.getCacheRebuildTimeout())
                .onErrorResume(exception -> ignoreCacheRebuildFailureReactive(conversationId, exception))
                .then(Mono.defer(() -> buildDatabaseContextReactive(userContext, taskStartResult, allMessages,
                    contextMessages, latestSummary)));
        });
        return context;
    }

    /** 基于摘要之后的有效消息构建模型上下文，必要时生成覆盖范围明确的新摘要。 */
    private Mono<AgentExecutionContext> buildDatabaseContextReactive(UserRequestContext userContext,
        TaskStartResult taskStartResult, List<ConversationMessageEntity> allMessages,
        List<ConversationMessageEntity> contextMessages, ConversationSummaryEntity latestSummary) {
        List<ConversationMessageEntity> eligible = selectMessagesAfterSummary(contextMessages, latestSummary,
            taskStartResult);
        String summaryContent = latestSummary == null ? null : latestSummary.getContent();
        String toolSummary = latestSummary == null ? null : latestSummary.getToolSummary();
        summaryContent = scopedSummary(taskStartResult, summaryContent);
        toolSummary = scopedToolSummary(taskStartResult, toolSummary);
        if (fitsContextLimit(taskStartResult, summaryContent, toolSummary, eligible)) {
            return Mono.just(createExecutionContext(taskStartResult, summaryContent, toolSummary, eligible));
        }
        if (resolveMode(taskStartResult) == ConversationMode.PROBLEM) {
            // 超限事实在首次模型调用前由 ModelContextManager 统一压缩，
            // 这里保留完整内容以便生成可信的工具进度摘要。
            return Mono.just(createExecutionContext(taskStartResult, summaryContent, toolSummary, eligible));
        }
        String conversationId = taskStartResult.task().getConversationId();
        Mono<ConversationSummaryResult> summaryResult = summaryService.summarizeForContextReactive(
            conversationId, allMessages, latestSummary,
            taskStartResult.task().getSystemPromptContent(), taskStartResult.userMessage().getContent());
        return summaryResult.flatMap(result -> updateCacheAndBuildContextReactive(
            userContext, taskStartResult, result));
    }

    /** 用数据库中的有效消息原子重建会话缓存，为后续请求恢复快速读取能力。 */
    private Mono<Void> rebuildConversationCacheReactive(UserRequestContext userContext, String conversationId,
        List<ConversationMessageEntity> messages, ConversationSummaryEntity summary) {
        List<ConversationCacheMessage> cachedMessages = messages.stream()
            .map(ConversationCacheMessage::from).toList();
        String content = summary == null ? null : summary.getContent();
        long lastSummarizedSequence = summary == null ? 0 : summary.getLastSummarizedSequence();
        String toolSummary = summary == null ? null : summary.getToolSummary();
        if (toolSummary == null || toolSummary.isBlank()) {
            return conversationCacheService.rebuildCacheReactive(userContext, conversationId, cachedMessages,
                content, lastSummarizedSequence);
        }
        return conversationCacheService.rebuildCacheReactive(userContext, conversationId, cachedMessages,
            content, toolSummary, lastSummarizedSequence);
    }

    /** 记录缓存修复失败但继续使用数据库数据，避免缓存故障扩大为任务失败。 */
    private Mono<Void> ignoreCacheRebuildFailureReactive(String conversationId, Throwable exception) {
        log.warn("会话缓存原子修复失败，将继续使用 MySQL 上下文，conversationId={}",
            conversationId, exception);
        return Mono.empty();
    }

    /** 保存新摘要元数据并构造最终模型上下文，确保摘要和原文消息范围一致。 */
    private Mono<AgentExecutionContext> updateCacheAndBuildContextReactive(UserRequestContext userContext,
        TaskStartResult taskStartResult, ConversationSummaryResult summaryResult) {
        return conversationCacheService.updateSummaryReactive(userContext, taskStartResult.task().getConversationId(),
                summaryResult.summary(), summaryResult.toolSummary(), summaryResult.lastSummarizedSequence())
            .thenReturn(createExecutionContext(taskStartResult, summaryResult.summary(), summaryResult.toolSummary(),
                summaryResult.recentMessages()));
    }

    /** 按模型可理解的顺序组装系统提示词、历史摘要、有效历史消息和当前用户问题。 */
    private AgentExecutionContext createExecutionContext(TaskStartResult taskStartResult, String summary,
        String toolSummary,
        List<ConversationMessageEntity> history) {
        List<LlmMessage> modelMessages = new ArrayList<>();
        modelMessages.add(LlmMessage.system(taskStartResult.task().getSystemPromptContent()));
        // Redis 命中时，历史短期记忆 = Hash.summary + Hash.tool_summary + List 最近配置轮次；
        // MySQL 回源时，history 可能是摘要之后的全部有效消息，不应机械理解为固定 12 轮。
        if (summary != null && !summary.isBlank()) {
            modelMessages.add(LlmMessage.system(SUMMARY_PREFIX + summary));
        }
        if (toolSummary != null && !toolSummary.isBlank()) {
            String renderedToolSummary = toolSummaryCodec.renderForModel(toolSummary,
                taskStartResult.task().getProblemId());
            if (!renderedToolSummary.isBlank()) {
                modelMessages.add(LlmMessage.system(renderedToolSummary));
            }
        }
        history.stream().map(this::toModelMessage).forEach(modelMessages::add);
        // 动态时间靠近当前用户消息，保持静态提示词前缀稳定，尽量复用模型的前缀缓存。
        modelMessages.add(LlmMessage.system(buildRuntimeContext()));
        modelMessages.add(LlmMessage.user(taskStartResult.userMessage().getContent()));
        ToolCallLimitTracker toolCallLimits = new ToolCallLimitTracker(toolCallProperties, comparisonKeyGenerator);
        AgentExecutionContext context = new AgentExecutionContext(taskStartResult.task().getId(),
            taskStartResult.task().getConversationId(),
            taskStartResult.task().getUserMessageId(), taskStartResult.task().getAssistantMessageId(),
            modelMessages, resolveMode(taskStartResult), taskStartResult.task().getProblemId(),
            taskStartResult.task().getCurrentExecutorId(),
            taskStartResult.task().getExecutionVersion(), System.nanoTime(), toolCallLimits);
        context.initializeToolSummary(toolSummary);
        return context;
    }

    /** 确定本次任务使用的对话模式，并兼容历史任务缺少模式字段的情况。 */
    private ConversationMode resolveMode(TaskStartResult taskStartResult) {
        if (taskStartResult.mode() != null) {
            return taskStartResult.mode();
        }
        return taskStartResult.task().getProblemId() == null
            ? ConversationMode.KNOWLEDGE : ConversationMode.PROBLEM;
    }

    /** 判断候选上下文是否满足 Token 上限，防止模型请求因上下文过大失败。 */
    private boolean fitsContextLimit(TaskStartResult taskStartResult, String summary, String toolSummary,
        List<ConversationMessageEntity> history) {
        int tokens = tokenEstimator.estimateTokens(taskStartResult.task().getSystemPromptContent())
            + tokenEstimator.estimateTokens(summary)
            + tokenEstimator.estimateTokens(toolSummaryCodec.renderForModel(toolSummary,
                taskStartResult.task().getProblemId()))
            + tokenEstimator.estimateTokens(buildRuntimeContext())
            + tokenEstimator.estimateTokens(taskStartResult.userMessage().getContent());
        tokens += history.stream().mapToInt(message ->
            tokenEstimator.estimateTokens(message.getContent())).sum();
        return tokens <= conversationProperties.getMaxContextTokens();
    }

    /**
     * 构建本次模型请求的动态时间上下文。
     *
     * <p>时间不写入静态系统提示词，而是作为末尾独立消息注入，避免每次请求改变提示词前缀；
     * 当前时间使用运行环境的系统时区，不使用业务任务时区或固定地区时区。</p>
     */
    private String buildRuntimeContext() {
        ZoneId systemZone = ZoneId.systemDefault();
        String currentTime = RUNTIME_TIME_FORMATTER.format(clock.instant().atZone(systemZone));
        return "当前系统时间：" + currentTime + "（系统时区：" + systemZone.getId()
            + "）。仅用于理解相对时间表达，不代表用户已经提供的事实。";
    }

    /** 选择尚未被摘要覆盖且允许进入模型上下文的用户和助手消息。 */
    private List<ConversationMessageEntity> selectMessagesAfterSummary(List<ConversationMessageEntity> messages,
        ConversationSummaryEntity summary, TaskStartResult taskStartResult) {
        long baseSummarySequence = summary == null ? 0 : summary.getLastSummarizedSequence();
        long lastSummarizedSequence = summarySequence(baseSummarySequence, taskStartResult);
        // 条件判断：排除失败消息、内部消息和已被摘要覆盖的历史内容。
        return messages.stream()
            .filter(this::canUseDatabaseMessage)
            .filter(message -> matchesProblem(message.getProblemId(), taskStartResult))
            .filter(message -> !isCurrentUserMessage(message, taskStartResult))
            .filter(message -> message.getEventType() != null || message.getSequenceNo() > lastSummarizedSequence)
            .toList();
    }

    /** 判断消息是否就是当前问题；当前问题会在上下文末尾单独追加，避免重复发送。
     * 这样可以保持动态内容始终位于上下文尾部。 */
    private boolean isCurrentUserMessage(ConversationMessageEntity message, TaskStartResult taskStartResult) {
        if (message.getEventType() != null) {
            return "USER_MESSAGE".equals(message.getEventType())
                && taskStartResult.task().getId().equals(message.getTaskId());
        }
        return message.getId() != null && taskStartResult.userMessage() != null
            && message.getId().equals(taskStartResult.userMessage().getId());
    }

    /** 判断缓存事件是否就是当前任务用户输入，避免事件和当前输入重复发送。 */
    private boolean isCurrentUserMessage(ConversationCacheMessage message, TaskStartResult taskStartResult) {
        return "USER_MESSAGE".equals(message.eventType())
            ? taskStartResult.task().getId().equals(message.taskId())
            : message.messageId() != null && taskStartResult.userMessage() != null
                && message.messageId().equals(taskStartResult.userMessage().getId());
    }

    /** 问题模式没有问题级摘要，必须保留该问题的完整历史。
     * 这样才能支持同一问题跨多轮任务继续排查，避免被会话级摘要游标截断。 */
    private long summarySequence(long sequence, TaskStartResult taskStartResult) {
        return resolveMode(taskStartResult) == ConversationMode.PROBLEM ? 0 : sequence;
    }

    /** 问题排查只读取当前 Problem 的消息；知识答疑沿用会话级上下文。 */
    private boolean matchesProblem(String messageProblemId, TaskStartResult taskStartResult) {
        if (resolveMode(taskStartResult) != ConversationMode.PROBLEM) {
            return true;
        }
        return taskStartResult.task().getProblemId() != null
            && taskStartResult.task().getProblemId().equals(messageProblemId);
    }

    /** 问题摘要暂不复用会话级摘要，避免新问题继承旧问题的压缩结论。 */
    private String scopedSummary(TaskStartResult taskStartResult, String summary) {
        return resolveMode(taskStartResult) == ConversationMode.PROBLEM ? null : summary;
    }

    /** 只恢复当前问题的工具排障进度，避免同一会话中的不同问题互相污染。 */
    private String scopedToolSummary(TaskStartResult taskStartResult, String toolSummary) {
        return toolSummaryCodec.selectForProblem(toolSummary, taskStartResult.task().getProblemId());
    }

    /** 判断缓存消息是否已完成且属于可参与模型推理的用户或助手消息。 */
    private boolean canUseCachedMessage(ConversationCacheMessage message) {
        return message.includedInContext() && "COMPLETED".equals(message.status())
            && ("TOOL".equals(message.role())
            || MessageRole.USER.name().equals(message.role())
            || MessageRole.ASSISTANT.name().equals(message.role()));
    }

    /** 判断数据库消息是否具备进入模型上下文的资格，排除失败和内部控制消息。 */
    private boolean canUseDatabaseMessage(ConversationMessageEntity message) {
        return message.isIncludedInContext() && "COMPLETED".equals(message.getStatus())
            && ("TOOL_CALL".equals(message.getEventType()) || "TOOL_RESULT".equals(message.getEventType())
            || MessageRole.USER.name().equals(message.getRole())
            || MessageRole.ASSISTANT.name().equals(message.getRole()));
    }

    /** 将 MySQL 事件转换为上下文消息结构，复用既有 Token 预算和模型适配流程。 */
    private ConversationMessageEntity toMessageEntity(ConversationEventEntity event) {
        ConversationMessageEntity message = new ConversationMessageEntity();
        message.setSequenceNo(event.getSequenceNo());
        message.setTaskId(event.getTaskId());
        message.setProblemId(event.getProblemId());
        message.setRole(event.getRole());
        message.setStatus(event.getStatus());
        message.setContent(event.getContent() == null ? "" : event.getContent());
        message.setIncludedInContext(true);
        message.setEventType(event.getEventType());
        message.setToolCallId(event.getToolCallId());
        message.setToolName(event.getToolName());
        message.setToolArgumentsJson(event.getToolArgumentsJson());
        message.setSnapshotKey(event.getSnapshotKey());
        return message;
    }

    /** 将缓存消息转换为统一数据库消息结构，同时保留会话顺序和原始内容。 */
    private ConversationMessageEntity toMessageEntity(ConversationCacheMessage message) {
        ConversationMessageEntity entity = new ConversationMessageEntity();
        entity.setId(message.messageId());
        entity.setSequenceNo(message.sequenceNo());
        entity.setTaskId(message.taskId());
        entity.setProblemId(message.problemId());
        entity.setPreviousMessageId(message.previousMessageId());
        entity.setRole(message.role());
        entity.setStatus(message.status());
        entity.setContent(message.content());
        entity.setIncludedInContext(message.includedInContext());
        entity.setEventType(message.eventType());
        entity.setToolCallId(message.toolCallId());
        entity.setToolName(message.toolName());
        entity.setToolArgumentsJson(message.toolArgumentsJson());
        entity.setSnapshotKey(message.snapshotKey());
        return entity;
    }

    /** 根据消息角色转换为模型领域消息，保证上下文构建不依赖供应商框架。 */
    private LlmMessage toModelMessage(ConversationMessageEntity message) {
        if ("TOOL_CALL".equals(message.getEventType())) {
            ToolCall call = new ToolCall(message.getToolCallId(), "function", message.getToolName(),
                message.getToolArgumentsJson());
            return LlmMessage.assistant(message.getContent(), List.of(call));
        }
        if ("TOOL_RESULT".equals(message.getEventType())) {
            return LlmMessage.tool(List.of(new ToolResult(message.getToolCallId(), message.getToolName(),
                message.getContent(), message.getSnapshotKey())));
        }
        if (MessageRole.USER.name().equals(message.getRole())) {
            return LlmMessage.user(message.getContent());
        }
        if (MessageRole.ASSISTANT.name().equals(message.getRole())) {
            return LlmMessage.assistant(message.getContent(), List.of());
        }
        throw AgentException.invalidRequest("上下文包含不支持的消息角色");
    }
}
