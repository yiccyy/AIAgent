package com.aiagent.agent.conversation.service;

import com.aiagent.agent.config.properties.AppProperties.ConversationProperties;
import com.aiagent.agent.context.ContextTokenEstimator;
import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.conversation.entity.ConversationMessageEntity;
import com.aiagent.agent.conversation.entity.ConversationSummaryEntity;
import com.aiagent.agent.conversation.enums.MessageRole;
import com.aiagent.agent.conversation.model.ConversationSummaryResult;
import com.aiagent.agent.llm.Llm;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.ModelCallScope;

import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * 为长会话生成摘要，同时永久保留 MySQL 中的原始消息。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationSummaryService {

    private static final int MAX_TOKENS_PER_SUMMARY_REQUEST = 6000;
    private static final String SUMMARY_SYSTEM_PROMPT = """
        你负责压缩用户与助手的历史会话，不负责总结工具结果和证据。
        只输出简洁中文，不得补充原文不存在的事实，不得输出隐藏思维过程。
        必须严格使用以下格式，摘要控制在 2000 字以内：
        【用户问题】用户希望解决的问题。
        【用户提供的信息】用户明确给出的事实、背景和补充条件。
        【已经达成的共识】用户与助手已经确认的处理方向和决定，
        不重复工具日志和指标内容。
        【会话约束与待确认】必须遵守的限制，以及仍需用户确认的信息。
        """;

    private final Llm llm;
    private final ConversationSummaryPersistenceService summaryPersistenceService;
    private final ConversationProperties conversationProperties;
    private final ContextTokenEstimator tokenEstimator;

    /**
     * 为本次模型请求生成可用的会话上下文。
     *
     * 方法会保留最近消息，把更早消息分批压缩进摘要，
     * 并在摘要后再次检查上下文长度。仍然超限时拒绝请求，
     * 避免模型收到超限上下文。
     */
    public Mono<ConversationSummaryResult> summarizeForContextReactive(String conversationId,
        List<ConversationMessageEntity> messages, ConversationSummaryEntity previous,
        String systemPrompt, String currentUserContent) {
        int retainedRounds = conversationProperties.getRecentMessageRounds();
        SummaryPlan plan = createSummaryPlan(messages, previous, retainedRounds);
        while (!fitsContextLimit(plan, systemPrompt, currentUserContent) && retainedRounds > 1) {
            plan = createSummaryPlan(messages, previous, --retainedRounds);
        }
        if (!fitsContextLimit(plan, systemPrompt, currentUserContent) && plan.messagesToSummarize().isEmpty()) {
            return Mono.error(AgentException.conflict(
                "最近一轮消息已超过上下文长度限制，请缩短问题或新建会话"));
        }
        SummaryPlan finalPlan = plan;
        // 起点：按批调用摘要模型；换源：保存摘要并转换成上下文结果；
        // 最后校验 Token 上限。
        Mono<String> updatedSummary = generateUpdatedSummaryReactive(
            previous, finalPlan.messagesToSummarize());
        Mono<ConversationSummaryResult> savedResult = updatedSummary.flatMap(summary ->
            saveAndCreateResultReactive(conversationId, summary, previous, finalPlan));
        return savedResult.flatMap(result -> validateContextSizeReactive(
            result, systemPrompt, currentUserContent));
    }

    /** 生成会话摘要，供上下文构建流程使用。 */
    public ConversationSummaryResult summarizeForContext(String conversationId,
        List<ConversationMessageEntity> messages, ConversationSummaryEntity previous,
        String systemPrompt, String currentUserContent) {
        int retainedRounds = conversationProperties.getRecentMessageRounds();
        SummaryPlan plan = createSummaryPlan(messages, previous, retainedRounds);
        while (!fitsContextLimit(plan, systemPrompt, currentUserContent) && retainedRounds > 1) {
            plan = createSummaryPlan(messages, previous, --retainedRounds);
        }
        if (!fitsContextLimit(plan, systemPrompt, currentUserContent) && plan.messagesToSummarize().isEmpty()) {
            throw AgentException.conflict(
                "最近一轮消息已超过上下文长度限制，请缩短问题或新建会话");
        }
        String updatedSummary = generateUpdatedSummary(previous, plan.messagesToSummarize());
        ConversationSummaryResult result = saveAndCreateResult(conversationId, updatedSummary, previous, plan);
        return validateContextSize(result, systemPrompt, currentUserContent);
    }

    /** 当历史消息明显变长时提前生成摘要，减少下一次任务的等待时间。 */
    public Mono<Void> refreshSummaryIfNeededReactive(String conversationId,
        List<ConversationMessageEntity> messages, ConversationSummaryEntity previous) {
        long userRounds = messages.stream().filter(this::isUserMessageAvailableForContext).count();
        if (userRounds <= conversationProperties.getRecentMessageRounds() * 2L) {
            return Mono.empty();
        }
        SummaryPlan plan = createSummaryPlan(messages, previous, conversationProperties.getRecentMessageRounds());
        if (plan.messagesToSummarize().isEmpty()) {
            return Mono.empty();
        }
        Mono<String> updatedSummary = generateUpdatedSummaryReactive(previous, plan.messagesToSummarize());
        Mono<ConversationSummaryResult> savedResult = updatedSummary.flatMap(summary ->
            saveAndCreateResultReactive(conversationId, summary, previous, plan));
        return savedResult.then();
    }

    /** 维护长会话摘要，任务终态已经提交后才调用，不参与任务事务。 */
    public void refreshSummaryIfNeeded(String conversationId,
        List<ConversationMessageEntity> messages, ConversationSummaryEntity previous) {
        long userRounds = messages.stream().filter(this::isUserMessageAvailableForContext).count();
        if (userRounds <= conversationProperties.getRecentMessageRounds() * 2L) {
            return;
        }
        SummaryPlan plan = createSummaryPlan(messages, previous, conversationProperties.getRecentMessageRounds());
        if (!plan.messagesToSummarize().isEmpty()) {
            String updatedSummary = generateUpdatedSummary(previous, plan.messagesToSummarize());
            saveAndCreateResult(conversationId, updatedSummary, previous, plan);
        }
    }

    /** 划分摘要范围和原文保留范围，只处理上次摘要之后的旧消息。 */
    private SummaryPlan createSummaryPlan(List<ConversationMessageEntity> messages,
        ConversationSummaryEntity previous, int retainedRounds) {
        List<ConversationMessageEntity> eligible = messages.stream().filter(this::canUseMessageInContext)
            .toList();
        int recentMessagesStart = findRecentMessagesStart(eligible, retainedRounds);
        long lastPreviouslySummarizedSequence = previous == null ? 0 : previous.getLastSummarizedSequence();
        List<ConversationMessageEntity> messagesToSummarize = eligible.subList(0, recentMessagesStart).stream()
            .filter(message -> message.getSequenceNo() > lastPreviouslySummarizedSequence).toList();
        List<ConversationMessageEntity> recentMessages = List.copyOf(
            eligible.subList(recentMessagesStart, eligible.size()));
        return new SummaryPlan(messagesToSummarize, recentMessages,
            previous == null ? "" : previous.getToolSummary());
    }

    /** 从会话尾部找到最近指定轮用户消息的起始位置，保证保留完整对话轮次。 */
    private int findRecentMessagesStart(List<ConversationMessageEntity> messages, int retainedRounds) {
        int userCount = 0;
        int recentMessagesStart = 0;
        for (int index = messages.size() - 1; index >= 0; index--) {
            if (MessageRole.USER.name().equals(messages.get(index).getRole())) {
                if (++userCount > retainedRounds) {
                    break;
                }
                // 一轮必须从 USER 开始，不能把上一轮助手回答拼入最近轮次。
                recentMessagesStart = index;
            }
        }
        return recentMessagesStart;
    }

    /** 按单次请求的 Token 上限切分旧消息，并按顺序合并到已有摘要。 */
    private Mono<String> generateUpdatedSummaryReactive(ConversationSummaryEntity previous,
        List<ConversationMessageEntity> messagesToSummarize) {
        String initial = previous == null ? "" : previous.getContent();
        if (messagesToSummarize.isEmpty()) {
            return Mono.just(initial);
        }
        Mono<String> updatedSummary = Mono.just(initial);
        for (List<ConversationMessageEntity> chunk : splitMessages(messagesToSummarize)) {
            updatedSummary = updatedSummary.flatMap(summary -> summarizeChunkReactive(summary, chunk));
        }
        return updatedSummary;
    }

    /** 按消息批次生成摘要，保证每一批都完成后才进入下一批。 */
    private String generateUpdatedSummary(ConversationSummaryEntity previous,
        List<ConversationMessageEntity> messagesToSummarize) {
        String updatedSummary = previous == null ? "" : previous.getContent();
        for (List<ConversationMessageEntity> chunk : splitMessages(messagesToSummarize)) {
            updatedSummary = summarizeChunk(updatedSummary, chunk);
        }
        return updatedSummary;
    }

    /** 用已有摘要和新增原文构造请求，调用不带工具的模型生成一版新摘要。 */
    private Mono<String> summarizeChunkReactive(String previousSummary, List<ConversationMessageEntity> chunk) {
        StringBuilder content = new StringBuilder();
        if (!previousSummary.isBlank()) {
            content.append("已有摘要：\n").append(previousSummary).append("\n\n");
        }
        content.append("需要继续压缩的会话：\n");
        chunk.forEach(message -> content.append(message.getRole()).append(": ")
            .append(message.getContent()).append('\n'));
        List<LlmMessage> prompt = List.of(LlmMessage.system(SUMMARY_SYSTEM_PROMPT),
            LlmMessage.user(content.toString()));
        return llm.generateSummaryReactive(prompt, ModelCallScope.summaryConversation(chunk.get(0).getConversationId()));
    }

    /** 用已有摘要和新增原文请求模型，避免在业务服务中出现 block。 */
    private String summarizeChunk(String previousSummary, List<ConversationMessageEntity> chunk) {
        StringBuilder content = new StringBuilder();
        if (!previousSummary.isBlank()) {
            content.append("已有摘要：\n").append(previousSummary).append("\n\n");
        }
        content.append("需要继续压缩的会话：\n");
        chunk.forEach(message -> content.append(message.getRole()).append(": ")
            .append(message.getContent()).append('\n'));
        List<LlmMessage> prompt = List.of(LlmMessage.system(SUMMARY_SYSTEM_PROMPT),
            LlmMessage.user(content.toString()));
        return llm.generateSummary(prompt, ModelCallScope.summaryConversation(chunk.get(0).getConversationId()));
    }

    /** 按保守 Token 估算切分消息，避免单个摘要请求不断增长。 */
    private List<List<ConversationMessageEntity>> splitMessages(
        List<ConversationMessageEntity> messages) {
        List<List<ConversationMessageEntity>> chunks = new ArrayList<>();
        List<ConversationMessageEntity> current = new ArrayList<>();
        int currentTokens = 0;
        for (ConversationMessageEntity message : messages) {
            int messageTokens = tokenEstimator.estimateTokens(message.getContent());
            if (!current.isEmpty() && currentTokens + messageTokens > MAX_TOKENS_PER_SUMMARY_REQUEST) {
                chunks.add(List.copyOf(current));
                current.clear();
                currentTokens = 0;
            }
            current.add(message);
            currentTokens += messageTokens;
        }
        if (!current.isEmpty()) {
            chunks.add(List.copyOf(current));
        }
        return List.copyOf(chunks);
    }

    /** 保存摘要和最后处理位置；并发重复保存时直接复用当前生成的摘要结果。 */
    private Mono<ConversationSummaryResult> saveAndCreateResultReactive(String conversationId, String summary,
        ConversationSummaryEntity previous, SummaryPlan plan) {
        if (plan.messagesToSummarize().isEmpty()) {
            long lastSummarizedSequence = previous == null ? 0 : previous.getLastSummarizedSequence();
            return Mono.just(new ConversationSummaryResult(summary, toolSummary(previous), lastSummarizedSequence,
                plan.recentMessages()));
        }
        long lastSummarizedSequence = plan.messagesToSummarize()
            .get(plan.messagesToSummarize().size() - 1).getSequenceNo();
        // 起点：写入摘要数据库；转换：把保存结果转成上下文摘要结果；
        // 异常时复用并发实例的相同范围结果。
        Mono<ConversationSummaryEntity> savedSummary = saveSummaryReactive(conversationId, summary, previous,
            lastSummarizedSequence, plan.messagesToSummarize().size());
        Mono<ConversationSummaryResult> result = savedSummary.map(saved ->
            new ConversationSummaryResult(saved.getContent(), saved.getToolSummary(),
                saved.getLastSummarizedSequence(), plan.recentMessages()));
        return result.onErrorResume(DuplicateKeyException.class, exception -> {
                log.info("相同消息范围的摘要已由其他实例保存，conversationId={}，"
                        + "lastSummarizedSequence={}",
                    conversationId, lastSummarizedSequence);
                return Mono.just(new ConversationSummaryResult(summary, toolSummary(previous), lastSummarizedSequence,
                    plan.recentMessages()));
        });
    }

    /** 保存摘要并返回上下文结果；重复范围由其他实例保存时复用本次生成内容。 */
    private ConversationSummaryResult saveAndCreateResult(String conversationId, String summary,
        ConversationSummaryEntity previous, SummaryPlan plan) {
        if (plan.messagesToSummarize().isEmpty()) {
            long lastSequence = previous == null ? 0 : previous.getLastSummarizedSequence();
            return new ConversationSummaryResult(summary, toolSummary(previous), lastSequence, plan.recentMessages());
        }
        long lastSequence = plan.messagesToSummarize()
            .get(plan.messagesToSummarize().size() - 1).getSequenceNo();
        try {
            ConversationSummaryEntity saved = saveSummary(conversationId, summary, previous, lastSequence,
                plan.messagesToSummarize().size());
            return new ConversationSummaryResult(saved.getContent(), saved.getToolSummary(),
                saved.getLastSummarizedSequence(), plan.recentMessages());
        } catch (DuplicateKeyException exception) {
            log.info("相同消息范围的摘要已由其他实例保存，conversationId={}，"
                    + "lastSummarizedSequence={}",
                conversationId, lastSequence);
            return new ConversationSummaryResult(summary, toolSummary(previous), lastSequence, plan.recentMessages());
        }
    }

    /** 兼容旧摘要调用，同时在已有工具摘要时将其带入新摘要记录。 */
    private Mono<ConversationSummaryEntity> saveSummaryReactive(String conversationId, String summary,
        ConversationSummaryEntity previous, long lastSequence, int messageCount) {
        if (previous == null || previous.getToolSummary() == null || previous.getToolSummary().isBlank()) {
            return summaryPersistenceService.saveSummaryReactive(conversationId, summary, lastSequence, messageCount);
        }
        return summaryPersistenceService.saveSummaryReactive(conversationId, summary, previous.getToolSummary(),
            lastSequence, messageCount);
    }

    /** 读取已有工具摘要，文本摘要刷新时不得清空工具层信息。 */
    private String toolSummary(ConversationSummaryEntity previous) {
        return previous == null ? "" : previous.getToolSummary();
    }

    /** 保存文本摘要并沿用已有工具摘要，避免刷新文本摘要时丢失工具信息。 */
    private ConversationSummaryEntity saveSummary(String conversationId, String summary,
        ConversationSummaryEntity previous, long lastSequence, int messageCount) {
        if (previous == null || previous.getToolSummary() == null || previous.getToolSummary().isBlank()) {
            return summaryPersistenceService.saveSummary(conversationId, summary, lastSequence, messageCount);
        }
        return summaryPersistenceService.saveSummary(conversationId, summary, previous.getToolSummary(), lastSequence,
            messageCount);
    }

    /** 估算系统提示词、历史消息和当前问题的 Token 总量，判断是否满足上下文上限。 */
    private boolean fitsContextLimit(SummaryPlan plan, String systemPrompt, String currentUserContent) {
        int tokens = tokenEstimator.estimateTokens(systemPrompt)
            + tokenEstimator.estimateTokens(currentUserContent);
        tokens += tokenEstimator.estimateTokens(plan.toolSummary());
        tokens += plan.recentMessages().stream().mapToInt(message ->
            tokenEstimator.estimateTokens(message.getContent())).sum();
        return tokens <= conversationProperties.getMaxContextTokens();
    }

    /** 重新计算摘要后的完整上下文长度，超限时返回明确错误。 */
    private Mono<ConversationSummaryResult> validateContextSizeReactive(ConversationSummaryResult summaryResult,
        String systemPrompt, String currentUserContent) {
        int tokens = tokenEstimator.estimateTokens(systemPrompt)
            + tokenEstimator.estimateTokens(currentUserContent)
            + tokenEstimator.estimateTokens(summaryResult.summary())
            + tokenEstimator.estimateTokens(summaryResult.toolSummary());
        tokens += summaryResult.recentMessages().stream().mapToInt(message ->
            tokenEstimator.estimateTokens(message.getContent())).sum();
        if (tokens > conversationProperties.getMaxContextTokens()) {
            return Mono.error(AgentException.conflict(
                "会话摘要后仍超过上下文长度限制，请新建会话"));
        }
        return Mono.just(summaryResult);
    }

    /** 检查摘要后的上下文长度，超限时立即拒绝本次任务。 */
    private ConversationSummaryResult validateContextSize(ConversationSummaryResult summaryResult,
        String systemPrompt, String currentUserContent) {
        int tokens = tokenEstimator.estimateTokens(systemPrompt)
            + tokenEstimator.estimateTokens(currentUserContent)
            + tokenEstimator.estimateTokens(summaryResult.summary())
            + tokenEstimator.estimateTokens(summaryResult.toolSummary());
        tokens += summaryResult.recentMessages().stream().mapToInt(message ->
            tokenEstimator.estimateTokens(message.getContent())).sum();
        if (tokens > conversationProperties.getMaxContextTokens()) {
            throw AgentException.conflict("会话摘要后仍超过上下文长度限制，请新建会话");
        }
        return summaryResult;
    }

    /** 判断消息是否可以进入下一次模型上下文，只接受成功的用户消息和助手回答。 */
    private boolean canUseMessageInContext(ConversationMessageEntity message) {
        return message.isIncludedInContext() && "COMPLETED".equals(message.getStatus())
            && (MessageRole.USER.name().equals(message.getRole())
            || MessageRole.ASSISTANT.name().equals(message.getRole()));
    }

    /** 判断消息是否是可以计入会话轮次的用户消息。 */
    private boolean isUserMessageAvailableForContext(ConversationMessageEntity message) {
        return canUseMessageInContext(message) && MessageRole.USER.name().equals(message.getRole());
    }

    /**
     * 摘要范围：messagesToSummarize 需要生成摘要，recentMessages 保留原文。
     */
    private static final class SummaryPlan {

        private final List<ConversationMessageEntity> messagesToSummarize;
        private final List<ConversationMessageEntity> recentMessages;
        private final String toolSummary;

        private SummaryPlan(List<ConversationMessageEntity> messagesToSummarize,
            List<ConversationMessageEntity> recentMessages, String toolSummary) {
            this.messagesToSummarize = messagesToSummarize;
            this.recentMessages = recentMessages;
            this.toolSummary = toolSummary == null ? "" : toolSummary;
        }

        private List<ConversationMessageEntity> messagesToSummarize() {
            return messagesToSummarize;
        }

        private List<ConversationMessageEntity> recentMessages() {
            return recentMessages;
        }

        private String toolSummary() {
            return toolSummary;
        }
    }
}
