package com.aiagent.agent.conversation.entity;

import java.time.LocalDateTime;
import lombok.Data;

/**
 * MySQL 会话消息记录。
 */
@Data
public class ConversationMessageEntity {

    private Long id;
    private String conversationId;
    private long sequenceNo;
    private String taskId;
    private Long previousMessageId;
    private String role;
    private String status;
    private String content;
    private boolean includedInContext;
    private LocalDateTime createdAt;
    private LocalDateTime completedAt;
}
