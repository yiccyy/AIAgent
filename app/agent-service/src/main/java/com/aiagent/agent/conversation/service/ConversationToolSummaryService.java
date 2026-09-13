package com.aiagent.agent.conversation.service;

import com.aiagent.agent.common.user.UserRequestContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 在工具结果压缩完成后持久化工具摘要，并同步 Redis 热缓存。 */
@Service
@RequiredArgsConstructor
public class ConversationToolSummaryService {

    private final ConversationSummaryPersistenceService persistenceService;
    private final ConversationCacheService cacheService;

    /** 将压缩阶段已经生成并校验的工具进度同步到 MySQL 和 Redis，不参与事件写入链路。 */
    public void refreshAfterCompression(UserRequestContext userContext, String conversationId,
        String toolSummary) {
        if (toolSummary == null || toolSummary.isBlank()) {
            return;
        }
        persistenceService.updateLatestToolSummary(conversationId, toolSummary);
        var latest = persistenceService.findLatestSummary(conversationId);
        long sequence = latest == null ? 0 : latest.getLastSummarizedSequence();
        String textSummary = latest == null ? "" : latest.getContent();
        cacheService.updateSummary(userContext, conversationId, textSummary, toolSummary, sequence);
    }
}
