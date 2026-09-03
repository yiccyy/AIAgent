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
import com.aiagent.agent.task.model.TaskStartResult;
import com.aiagent.agent.tool.model.ToolCallLimitTracker;
import com.aiagent.agent.tool.service.ToolCallComparisonKeyGenerator;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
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
    public Mono<AgentExecutionContext> buildContext(UserRequestContext userContext, TaskStartResult taskStartResult) {
        String conversationId = taskStartResult.task().getConversationId();
        // 起点：读取 Redis 会话缓存；换源：缓存可用继续使用，否则从 MySQL 重新读取。
        Mono<ConversationCacheData> cacheData = conversationCacheService.loadRecentMessages(userContext, conversationId);
        return cacheData.flatMap(data -> chooseContextSource(userContext, taskStartResult, data));
    }

    /** 判断缓存是否可直接使用，并把缓存数据换成最终模型上下文。 */
    private Mono<AgentExecutionContext> chooseContextSource(UserRequestContext userContext, TaskStartResult taskStartResult,
        ConversationCacheData cacheData) {
        return canUseCachedConversation(cacheData)
            ? buildFromCache(taskStartResult, cacheData)
            : buildFromDatabase(userContext, taskStartResult);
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
    private Mono<AgentExecutionContext> buildFromCache(TaskStartResult taskStartResult,
        ConversationCacheData cacheData) {
        // 条件判断：只保留完成、允许进入上下文且没有被摘要覆盖的缓存消息。
        List<ConversationMessageEntity> history = selectCachedHistory(cacheData);
        if (!fitsContextLimit(taskStartResult, cacheData.summary(), history)) {
            UserRequestContext userContext = new UserRequestContext(taskStartResult.task().getTenantId(),
                taskStartResult.task().getUserId());
            return buildFromDatabase(userContext, taskStartResult);
        }
        return Mono.just(createExecutionContext(taskStartResult, cacheData.summary(), history));
    }

    /** 从缓存消息中筛选本轮可以交给模型的历史内容，并转换为数据库消息结构。 */
    private List<ConversationMessageEntity> selectCachedHistory(ConversationCacheData cacheData) {
        return cacheData.messages().stream()
            .filter(this::canUseCachedMessage)
            .filter(message -> message.sequenceNo() > cacheData.lastSummarizedSequence())
            .map(this::toMessageEntity)
            .toList();
    }

    /** 从数据库恢复可信会话上下文，并在修复缓存和生成摘要时明确消息范围。 */
    private Mono<AgentExecutionContext> buildFromDatabase(UserRequestContext userContext,
        TaskStartResult taskStartResult) {
        String conversationId = taskStartResult.task().getConversationId();
        Mono<List<ConversationMessageEntity>> messages = conversationQueryService.listAllMessages(conversationId);
        Mono<Optional<ConversationSummaryEntity>> summary = conversationQueryService.findLatestSummary(conversationId);
        // 两个起点：同时查完整消息和最新摘要；换源：合并后修复缓存，再构建上下文。
        Mono<AgentExecutionContext> context = Mono.zip(messages, summary).flatMap(tuple -> {
            List<ConversationMessageEntity> allMessages = tuple.getT1();
            ConversationSummaryEntity latestSummary = tuple.getT2().orElse(null);
            List<ConversationMessageEntity> cacheMessages = allMessages.stream()
                .filter(this::canUseDatabaseMessage).toList();
            return rebuildConversationCache(userContext, conversationId, cacheMessages, latestSummary)
                .timeout(conversationProperties.getCacheRebuildTimeout())
                .onErrorResume(exception -> ignoreCacheRebuildFailure(conversationId, exception))
                .then(Mono.defer(() -> buildDatabaseContext(userContext, taskStartResult, allMessages,
                    latestSummary)));
        });
        return context;
    }

    /** 基于摘要之后的有效消息构建模型上下文，必要时生成覆盖范围明确的新摘要。 */
    private Mono<AgentExecutionContext> buildDatabaseContext(UserRequestContext userContext,
        TaskStartResult taskStartResult, List<ConversationMessageEntity> allMessages,
        ConversationSummaryEntity latestSummary) {
        List<ConversationMessageEntity> eligible = selectMessagesAfterSummary(allMessages, latestSummary);
        String summaryContent = latestSummary == null ? null : latestSummary.getContent();
        if (fitsContextLimit(taskStartResult, summaryContent, eligible)) {
            return Mono.just(createExecutionContext(taskStartResult, summaryContent, eligible));
        }
        String conversationId = taskStartResult.task().getConversationId();
        Mono<ConversationSummaryResult> summaryResult = summaryService.summarizeForContext(
            conversationId, allMessages, latestSummary,
            taskStartResult.task().getSystemPromptContent(), taskStartResult.userMessage().getContent());
        return summaryResult.flatMap(result -> updateCacheAndBuildContext(
            userContext, taskStartResult, result));
    }

    /** 用数据库中的有效消息原子重建会话缓存，为后续请求恢复快速读取能力。 */
    private Mono<Void> rebuildConversationCache(UserRequestContext userContext, String conversationId,
        List<ConversationMessageEntity> messages, ConversationSummaryEntity summary) {
        List<ConversationCacheMessage> cachedMessages = messages.stream()
            .map(ConversationCacheMessage::from).toList();
        String content = summary == null ? null : summary.getContent();
        long lastSummarizedSequence = summary == null ? 0 : summary.getLastSummarizedSequence();
        return conversationCacheService.rebuildCache(userContext, conversationId, cachedMessages,
            content, lastSummarizedSequence);
    }

    /** 记录缓存修复失败但继续使用数据库数据，避免缓存故障扩大为任务失败。 */
    private Mono<Void> ignoreCacheRebuildFailure(String conversationId, Throwable exception) {
        log.warn("会话缓存原子修复失败，将继续使用 MySQL 上下文，conversationId={}",
            conversationId, exception);
        return Mono.empty();
    }

    /** 保存新摘要元数据并构造最终模型上下文，确保摘要和原文消息范围一致。 */
    private Mono<AgentExecutionContext> updateCacheAndBuildContext(UserRequestContext userContext,
        TaskStartResult taskStartResult, ConversationSummaryResult summaryResult) {
        return conversationCacheService.updateSummary(userContext, taskStartResult.task().getConversationId(),
                summaryResult.summary(), summaryResult.lastSummarizedSequence())
            .thenReturn(createExecutionContext(taskStartResult, summaryResult.summary(),
                summaryResult.recentMessages()));
    }

    /** 按模型可理解的顺序组装系统提示词、历史摘要、有效历史消息和当前用户问题。 */
    private AgentExecutionContext createExecutionContext(TaskStartResult taskStartResult, String summary,
        List<ConversationMessageEntity> history) {
        List<Message> modelMessages = new ArrayList<>();
        modelMessages.add(new SystemMessage(taskStartResult.task().getSystemPromptContent()));
        if (summary != null && !summary.isBlank()) {
            modelMessages.add(new SystemMessage(SUMMARY_PREFIX + summary));
        }
        history.stream().map(this::toModelMessage).forEach(modelMessages::add);
        modelMessages.add(new UserMessage(taskStartResult.userMessage().getContent()));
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
        ConversationSummaryEntity summary) {
        long lastSummarizedSequence = summary == null ? 0 : summary.getLastSummarizedSequence();
        // 条件判断：排除失败消息、内部消息和已被摘要覆盖的历史内容。
        return messages.stream()
            .filter(this::canUseDatabaseMessage)
            .filter(message -> message.getSequenceNo() > lastSummarizedSequence)
            .toList();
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
        entity.setPreviousMessageId(message.previousMessageId());
        entity.setRole(message.role());
        entity.setStatus(message.status());
        entity.setContent(message.content());
        entity.setIncludedInContext(message.includedInContext());
        return entity;
    }

    /** 根据消息角色转换为 Spring AI 消息，保证历史内容能被模型正确理解。 */
    private Message toModelMessage(ConversationMessageEntity message) {
        if (MessageRole.USER.name().equals(message.getRole())) {
            return new UserMessage(message.getContent());
        }
        if (MessageRole.ASSISTANT.name().equals(message.getRole())) {
            return new AssistantMessage(message.getContent());
        }
        throw AgentException.invalidRequest("上下文包含不支持的消息角色");
    }
}
