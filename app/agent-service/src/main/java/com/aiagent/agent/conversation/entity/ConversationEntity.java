package com.aiagent.agent.conversation.entity;

import java.time.Instant;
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
    private String titleSource;
    private String status;
    private String mode;
    private String activeTaskId;
    private String activeProblemId;
    private long nextSequence;
    /** 下一条会话事件序号，与公开消息序号分开，避免工具事件占用展示消息序号。 */
    private long nextEventSequence;
    private long version;
    private Instant createdAt;
    private Instant updatedAt;
    private Instant archivedAt;
    private Instant deletedAt;
}
