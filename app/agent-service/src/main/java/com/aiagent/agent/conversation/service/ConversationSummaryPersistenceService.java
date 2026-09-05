package com.aiagent.agent.conversation.service;

import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.conversation.entity.ConversationSummaryEntity;
import com.aiagent.agent.conversation.repository.ConversationMapper;

import java.time.LocalDateTime;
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

    /** 1、创建摘要记录；2、保存最后一条已摘要消息序号；3、返回保存结果。 */
    public Mono<ConversationSummaryEntity> saveSummaryReactive(String conversationId, String content,
        long lastSummarizedSequence, int summarizedMessageCount) {
        return databaseOperationExecutor.executeReactive(() -> {
            return saveSummary(conversationId, content, lastSummarizedSequence, summarizedMessageCount);
        });
    }

    /** 保存摘要，事务只包含摘要表写入，供上下文构建流程调用。 */
    public ConversationSummaryEntity saveSummary(String conversationId, String content,
        long lastSummarizedSequence, int summarizedMessageCount) {
        return databaseOperationExecutor.execute(() -> {
            ConversationSummaryEntity summary = new ConversationSummaryEntity();
            summary.setConversationId(conversationId);
            summary.setContent(content);
            summary.setLastSummarizedSequence(lastSummarizedSequence);
            summary.setSummarizedMessageCount(summarizedMessageCount);
            summary.setCreatedAt(LocalDateTime.now());
            conversationMapper.insertSummary(summary);
            return summary;
        });
    }
}
