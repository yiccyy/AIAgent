package com.aiagent.agent.conversation.service;

import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.conversation.entity.ConversationSummaryEntity;
import com.aiagent.agent.conversation.repository.ConversationMapper;

import java.time.Clock;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * 保存会话摘要及其覆盖到的最后一条消息序号。
 */
@Service
@RequiredArgsConstructor
public class ConversationSummaryPersistenceService {

    private final ConversationMapper conversationMapper;
    private final DatabaseOperationExecutor databaseOperationExecutor;
    private final Clock clock;

    /** 1、创建摘要记录；2、保存最后一条已摘要消息序号；3、返回保存结果。 */
    public Mono<ConversationSummaryEntity> saveSummaryReactive(String conversationId, String content,
        long lastSummarizedSequence, int summarizedMessageCount) {
        return databaseOperationExecutor.executeReactive(() -> {
            return saveSummary(conversationId, content, "", lastSummarizedSequence, summarizedMessageCount);
        });
    }

    /** 保存文本摘要和工具摘要，两个摘要共用同一处理边界。 */
    public Mono<ConversationSummaryEntity> saveSummaryReactive(String conversationId, String content,
        String toolSummary, long lastSummarizedSequence, int summarizedMessageCount) {
        return databaseOperationExecutor.executeReactive(() ->
            saveSummary(conversationId, content, toolSummary, lastSummarizedSequence, summarizedMessageCount));
    }

    /** 保存摘要，事务只包含摘要表写入，供上下文构建流程调用。 */
    public ConversationSummaryEntity saveSummary(String conversationId, String content,
        long lastSummarizedSequence, int summarizedMessageCount) {
        return saveSummary(conversationId, content, "", lastSummarizedSequence, summarizedMessageCount);
    }

    /** 保存摘要记录，工具摘要为空时保留默认空值，兼容历史文本摘要调用方。 */
    public ConversationSummaryEntity saveSummary(String conversationId, String content, String toolSummary,
        long lastSummarizedSequence, int summarizedMessageCount) {
        return databaseOperationExecutor.execute(() -> {
            ConversationSummaryEntity summary = new ConversationSummaryEntity();
            summary.setConversationId(conversationId);
            summary.setContent(content);
            summary.setToolSummary(toolSummary == null ? "" : toolSummary);
            summary.setLastSummarizedSequence(lastSummarizedSequence);
            summary.setSummarizedMessageCount(summarizedMessageCount);
            summary.setCreatedAt(clock.instant());
            conversationMapper.insertSummary(summary);
            return summary;
        });
    }

    /** 更新最新摘要记录中的工具摘要，不新增事件或覆盖用户/助手文本摘要。 */
    public void updateLatestToolSummary(String conversationId, String toolSummary) {
        databaseOperationExecutor.execute(() -> {
            ConversationSummaryEntity latest = conversationMapper.findLatestSummary(conversationId);
            if (latest != null) {
                conversationMapper.updateToolSummary(latest.getId(), toolSummary == null ? "" : toolSummary);
            } else if (toolSummary != null && !toolSummary.isBlank()) {
                ConversationSummaryEntity initial = new ConversationSummaryEntity();
                initial.setConversationId(conversationId);
                initial.setContent("");
                initial.setToolSummary(toolSummary);
                initial.setLastSummarizedSequence(0);
                initial.setSummarizedMessageCount(0);
                initial.setCreatedAt(clock.instant());
                conversationMapper.insertSummary(initial);
            }
            return null;
        });
    }

    /** 查询最新摘要，供工具摘要更新后同步读取摘要游标和文本摘要。 */
    public ConversationSummaryEntity findLatestSummary(String conversationId) {
        return databaseOperationExecutor.execute(() -> conversationMapper.findLatestSummary(conversationId));
    }
}
