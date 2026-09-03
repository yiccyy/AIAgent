package com.aiagent.agent.conversation.entity;

import java.time.LocalDateTime;
import lombok.Data;

/**
 * MySQL 会话记录。
 */
@Data
public class ConversationEntity {

    private String id;
    private String tenantId;
    private String userId;
    private String title;
    private String status;
    private String mode;
    private String activeTaskId;
    private String activeProblemId;
    private long nextSequence;
    private long version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime archivedAt;
    private LocalDateTime deletedAt;
}
