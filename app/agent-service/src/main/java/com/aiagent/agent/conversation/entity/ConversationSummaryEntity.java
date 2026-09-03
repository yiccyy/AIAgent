package com.aiagent.agent.conversation.entity;

import java.time.LocalDateTime;
import lombok.Data;

/**
 * MySQL 会话摘要记录。
 */
@Data
public class ConversationSummaryEntity {

    private Long id;
    private String conversationId;
    private String content;
    private long lastSummarizedSequence;
    private int summarizedMessageCount;
    private LocalDateTime createdAt;
}
