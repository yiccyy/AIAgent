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
    /** 消息所属的问题；按问题隔离排障上下文，避免新问题继承旧问题事实。 */
    private String problemId;
    private Long previousMessageId;
    private String role;
    private String status;
    private String content;
    private boolean includedInContext;
    private LocalDateTime createdAt;
    private LocalDateTime completedAt;
}
