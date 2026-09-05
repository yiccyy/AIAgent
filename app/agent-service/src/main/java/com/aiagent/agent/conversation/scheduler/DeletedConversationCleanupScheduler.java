package com.aiagent.agent.conversation.scheduler;

import com.aiagent.agent.conversation.service.ConversationManagementService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 定期清理超过保留时间的已删除会话。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DeletedConversationCleanupScheduler {

    private final ConversationManagementService conversationManagementService;

    /** 1、按配置周期检查已删除会话；2、分批永久删除超过保留时间的数据。 */
    @Scheduled(
        initialDelayString = "${app.conversation.cleanup-initial-delay}",
        fixedDelayString = "${app.conversation.cleanup-interval}"
    )
    public void cleanupDeletedConversations() {
        try {
            int count = conversationManagementService.deleteConversationsPastRetention();
            log.info("已删除会话清理完成，count={}", count);
        } catch (RuntimeException exception) {
            log.error("清理已删除会话失败", exception);
        }
    }
}
