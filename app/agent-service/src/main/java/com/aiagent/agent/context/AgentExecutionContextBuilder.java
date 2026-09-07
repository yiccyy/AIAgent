package com.aiagent.agent.context;

import com.aiagent.agent.config.properties.AppProperties.ConversationProperties;
import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.conversation.cache.ConversationCacheData;
import com.aiagent.agent.conversation.cache.ConversationCacheMessage;
import com.aiagent.agent.conversation.entity.ConversationMessageEntity;
import com.aiagent.agent.conversation.entity.ConversationSummaryEntity;
import com.aiagent.agent.conversation.enums.ConversationMode;
import com.aiagent.agent.conversation.enums.MessageRole;
import com.aiagent.agent.conversation.model.ConversationSummaryResult;
import com.aiagent.agent.conversation.service.ConversationCacheService;
import com.aiagent.agent.conversation.service.ConversationQueryService;
import com.aiagent.agent.conversation.service.ConversationSummaryService;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.task.model.TaskStartResult;
import com.aiagent.agent.tool.model.ToolCallLimitTracker;
import com.aiagent.agent.tool.service.ToolCallComparisonKeyGenerator;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * 根据系统提示词、会话摘要、最近成功消息和当前问题构建模型上下文。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AgentExecutionContextBuilder {

    private static final String SUMMARY_PREFIX = "历史会话摘要，仅记录已确认的信息：\n";

    private final ConversationCacheService conversationCacheService;
    private final ConversationQueryService conversationQueryService;
    private final ConversationSummaryService summaryService;
    private final ConversationProperties conversationProperties;
    private final ToolCallProperties toolCallProperties;
    private final ToolCallComparisonKeyGenerator comparisonKeyGenerator;
    private final ContextTokenEstimator tokenEstimator;

    /** 为模型请求构建可信且不超限的上下文，优先复用缓存并在必要时回源和摘要。 */
    public Mono<AgentExecutionContext> buildContextReactive(UserRequestContext userContext,
        TaskStartResult taskStartResult) {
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
        ConversationCacheData cacheData = conversationCacheService.loadRecentMessages(userContext,
            taskStartResult.task().getConversationId());
        if (resolveMode(taskStartResult) == ConversationMode.KNOWLEDGE && canUseCachedConversation(cacheData)) {
            List<ConversationMessageEntity> history = selectCachedHistory(cacheData, taskStartResult);
            String summary = scopedSummary(taskStartResult, cacheData.summary());
            if (fitsContextLimit(taskStartResult, summary, history)) {
                return createExecutionContext(taskStartResult, summary, history);
            }
        }
        return buildContextFromDatabase(userContext, taskStartResult);
    }

    /** 从 MySQL 读取完整历史，必要时生成摘要，再构建最终 messages。 */
    private AgentExecutionContext buildContextFromDatabase(UserRequestContext userContext,
        TaskStartResult taskStartResult) {
        String conversationId = taskStartResult.task().getConversationId();
        List<ConversationMessageEntity> allMessages = conversationQueryService.listAllMessages(conversationId);
        ConversationSummaryEntity latestSummary = conversationQueryService.findLatestSummary(conversationId)
            .orElse(null);
        List<ConversationMessageEntity> cacheMessages = allMessages.stream()
            .filter(this::canUseDatabaseMessage).toList();
        try {
            rebuildConversationCache(userContext, conversationId, cacheMessages, latestSummary);
        } catch (RuntimeException exception) {
            log.warn("会话缓存修复失败，将继续使用 MySQL 上下文，conversationId={}",
                conversationId, exception);
        }
        List<ConversationMessageEntity> eligible = selectMessagesAfterSummary(allMessages, latestSummary,
            taskStartResult);
        String summary = scopedSummary(taskStartResult, latestSummary == null ? null : latestSummary.getContent());
        if (fitsContextLimit(taskStartResult, summary, eligible)) {
            return createExecutionContext(taskStartResult, summary, eligible);
        }
        if (resolveMode(taskStartResult) == ConversationMode.PROBLEM) {
            throw AgentException.conflict(
                "当前问题上下文超过长度限制，请缩小问题范围或新建会话");
        }
        ConversationSummaryResult result = summaryService.summarizeForContext(conversationId, allMessages,
            latestSummary, taskStartResult.task().getSystemPromptContent(), taskStartResult.userMessage().getContent());
        conversationCacheService.updateSummary(userContext, conversationId, result.summary(),
            result.lastSummarizedSequence());
        return createExecutionContext(taskStartResult, result.summary(), result.recentMessages());
    }

    /** 重建缓存；Redis 故障交给上层决定是否继续使用数据库。 */
    private void rebuildConversationCache(UserRequestContext userContext, String conversationId,
        List<ConversationMessageEntity> messages, ConversationSummaryEntity summary) {
        List<ConversationCacheMessage> cachedMessages = messages.stream()
            .map(ConversationCacheMessage::from).toList();
        String content = summary == null ? null : summary.getContent();
        long lastSequence = summary == null ? 0 : summary.getLastSummarizedSequence();
        conversationCacheService.rebuildCache(userContext, conversationId, cachedMessages,
            content, lastSequence);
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
        if (cacheData.messages().isEmpty()) {
            return false;
        }
        return cacheData.summary() != null
            || cacheData.userMessageCount() <= conversationProperties.getRecentMessageRounds();
    }

    /** 从缓存构建上下文，并在缓存内容不完整或超限时切换到数据库路径。 */
    private Mono<AgentExecutionContext> buildFromCacheReactive(TaskStartResult taskStartResult,
        ConversationCacheData cacheData) {
        // Redis 命中时，短期会话记忆由 Hash.summary 加上 List 最近 12 个用户轮次组成；
        // 当前 history 已由缓存服务按轮次截取，summary 则在 createExecutionContext 中拼接。
        // 条件判断：只保留完成、允许进入上下文且没有被摘要覆盖的缓存消息。
        List<ConversationMessageEntity> history = selectCachedHistory(cacheData, taskStartResult);
        String summary = scopedSummary(taskStartResult, cacheData.summary());
        if (!fitsContextLimit(taskStartResult, summary, history)) {
            UserRequestContext userContext = new UserRequestContext(taskStartResult.task().getTenantId(),
                taskStartResult.task().getUserId());
            return buildFromDatabaseReactive(userContext, taskStartResult);
        }
        return Mono.just(createExecutionContext(taskStartResult, summary, history));
    }

    /** 从缓存消息中筛选本轮可以交给模型的历史内容，并转换为数据库消息结构。 */
    private List<ConversationMessageEntity> selectCachedHistory(ConversationCacheData cacheData,
        TaskStartResult taskStartResult) {
        return cacheData.messages().stream()
            .filter(this::canUseCachedMessage)
            .filter(message -> matchesProblem(message.problemId(), taskStartResult))
            .filter(message -> message.sequenceNo() > summarySequence(
                cacheData.lastSummarizedSequence(), taskStartResult))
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
        // 两个起点：同时查完整消息和最新摘要；换源：合并后修复缓存，再构建上下文。
        Mono<AgentExecutionContext> context = Mono.zip(messages, summary).flatMap(tuple -> {
            List<ConversationMessageEntity> allMessages = tuple.getT1();
            ConversationSummaryEntity latestSummary = tuple.getT2().orElse(null);
            List<ConversationMessageEntity> cacheMessages = allMessages.stream()
                .filter(this::canUseDatabaseMessage).toList();
            return rebuildConversationCacheReactive(userContext, conversationId, cacheMessages, latestSummary)
                .timeout(conversationProperties.getCacheRebuildTimeout())
                .onErrorResume(exception -> ignoreCacheRebuildFailureReactive(conversationId, exception))
                .then(Mono.defer(() -> buildDatabaseContextReactive(userContext, taskStartResult, allMessages,
                    latestSummary)));
        });
        return context;
    }

    /** 基于摘要之后的有效消息构建模型上下文，必要时生成覆盖范围明确的新摘要。 */
    private Mono<AgentExecutionContext> buildDatabaseContextReactive(UserRequestContext userContext,
        TaskStartResult taskStartResult, List<ConversationMessageEntity> allMessages,
        ConversationSummaryEntity latestSummary) {
        List<ConversationMessageEntity> eligible = selectMessagesAfterSummary(allMessages, latestSummary,
            taskStartResult);
        String summaryContent = latestSummary == null ? null : latestSummary.getContent();
        summaryContent = scopedSummary(taskStartResult, summaryContent);
        if (fitsContextLimit(taskStartResult, summaryContent, eligible)) {
            return Mono.just(createExecutionContext(taskStartResult, summaryContent, eligible));
        }
        if (resolveMode(taskStartResult) == ConversationMode.PROBLEM) {
            return Mono.error(AgentException.conflict(
                "当前问题上下文超过长度限制，请缩小问题范围或新建会话"));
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
        return conversationCacheService.rebuildCacheReactive(userContext, conversationId, cachedMessages,
            content, lastSummarizedSequence);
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
                summaryResult.summary(), summaryResult.lastSummarizedSequence())
            .thenReturn(createExecutionContext(taskStartResult, summaryResult.summary(),
                summaryResult.recentMessages()));
    }

    /** 按模型可理解的顺序组装系统提示词、历史摘要、有效历史消息和当前用户问题。 */
    private AgentExecutionContext createExecutionContext(TaskStartResult taskStartResult, String summary,
        List<ConversationMessageEntity> history) {
        List<LlmMessage> modelMessages = new ArrayList<>();
        modelMessages.add(LlmMessage.system(taskStartResult.task().getSystemPromptContent()));
        // Redis 命中时，历史短期记忆 = Hash.summary + List 最近配置轮次（当前默认 12 轮）；
        // MySQL 回源时，history 可能是摘要之后的全部有效消息，不应机械理解为固定 12 轮。
        if (summary != null && !summary.isBlank()) {
            modelMessages.add(LlmMessage.system(SUMMARY_PREFIX + summary));
        }
        history.stream().map(this::toModelMessage).forEach(modelMessages::add);
        modelMessages.add(LlmMessage.user(taskStartResult.userMessage().getContent()));
        ToolCallLimitTracker toolCallLimits = new ToolCallLimitTracker(toolCallProperties, comparisonKeyGenerator);
        return new AgentExecutionContext(taskStartResult.task().getId(), taskStartResult.task().getConversationId(),
            taskStartResult.task().getUserMessageId(), taskStartResult.task().getAssistantMessageId(),
            modelMessages, resolveMode(taskStartResult), taskStartResult.task().getProblemId(),
            taskStartResult.task().getCurrentExecutorId(),
            taskStartResult.task().getExecutionVersion(), System.nanoTime(), toolCallLimits);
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
    private boolean fitsContextLimit(TaskStartResult taskStartResult, String summary,
        List<ConversationMessageEntity> history) {
        int tokens = tokenEstimator.estimateTokens(taskStartResult.task().getSystemPromptContent())
            + tokenEstimator.estimateTokens(summary)
            + tokenEstimator.estimateTokens(taskStartResult.userMessage().getContent());
        tokens += history.stream().mapToInt(message ->
            tokenEstimator.estimateTokens(message.getContent())).sum();
        return tokens <= conversationProperties.getMaxContextTokens();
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
            .filter(message -> message.getSequenceNo() > lastSummarizedSequence)
            .toList();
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

    /** 判断缓存消息是否已完成且属于可参与模型推理的用户或助手消息。 */
    private boolean canUseCachedMessage(ConversationCacheMessage message) {
        return message.includedInContext() && "COMPLETED".equals(message.status())
            && (MessageRole.USER.name().equals(message.role())
            || MessageRole.ASSISTANT.name().equals(message.role()));
    }

    /** 判断数据库消息是否具备进入模型上下文的资格，排除失败和内部控制消息。 */
    private boolean canUseDatabaseMessage(ConversationMessageEntity message) {
        return message.isIncludedInContext() && "COMPLETED".equals(message.getStatus())
            && (MessageRole.USER.name().equals(message.getRole())
            || MessageRole.ASSISTANT.name().equals(message.getRole()));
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
        return entity;
    }

    /** 根据消息角色转换为模型领域消息，保证上下文构建不依赖供应商框架。 */
    private LlmMessage toModelMessage(ConversationMessageEntity message) {
        if (MessageRole.USER.name().equals(message.getRole())) {
            return LlmMessage.user(message.getContent());
        }
        if (MessageRole.ASSISTANT.name().equals(message.getRole())) {
            return LlmMessage.assistant(message.getContent(), List.of());
        }
        throw AgentException.invalidRequest("上下文包含不支持的消息角色");
    }
}
