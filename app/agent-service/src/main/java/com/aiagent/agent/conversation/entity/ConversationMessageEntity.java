package com.aiagent.agent.conversation.entity;

import java.time.Instant;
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
    /** Redis 事件缓存字段；普通会话消息为空。 */
    private String eventType;
    private String toolCallId;
    private String toolName;
    private String toolArgumentsJson;
    /** 工具结果的隐藏快照引用，供上下文老化时生成 REFERENCE_ONLY。 */
    private String snapshotKey;
    private Instant createdAt;
    private Instant completedAt;
}
