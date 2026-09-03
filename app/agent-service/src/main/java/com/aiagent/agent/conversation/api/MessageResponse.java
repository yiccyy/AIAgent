package com.aiagent.agent.conversation.api;

import com.aiagent.agent.conversation.entity.ConversationMessageEntity;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.LocalDateTime;
import lombok.EqualsAndHashCode;
import lombok.ToString;

/**
 * 会话历史消息响应。
 */
@EqualsAndHashCode
@ToString
public final class MessageResponse {

    private final Long id;
    private final long sequenceNo;
    private final String taskId;
    private final Long previousMessageId;
    private final String role;
    private final String status;
    private final String content;
    private final LocalDateTime createdAt;
    private final LocalDateTime completedAt;

    public MessageResponse(Long id, long sequenceNo, String taskId, Long previousMessageId, String role,
        String status, String content, LocalDateTime createdAt, LocalDateTime completedAt) {
        this.id = id;
        this.sequenceNo = sequenceNo;
        this.taskId = taskId;
        this.previousMessageId = previousMessageId;
        this.role = role;
        this.status = status;
        this.content = content;
        this.createdAt = createdAt;
        this.completedAt = completedAt;
    }

    /** 1、读取数据库消息；2、保留消息创建和完成时间；3、保留失败和取消状态供页面明确展示。 */
    public static MessageResponse from(ConversationMessageEntity entity) {
        return new MessageResponse(entity.getId(), entity.getSequenceNo(), entity.getTaskId(),
            entity.getPreviousMessageId(), entity.getRole(), entity.getStatus(), entity.getContent(),
            entity.getCreatedAt(), entity.getCompletedAt());
    }

    @JsonProperty("id") public Long id() { return id; }
    @JsonProperty("sequenceNo") public long sequenceNo() { return sequenceNo; }
    @JsonProperty("taskId") public String taskId() { return taskId; }
    @JsonProperty("previousMessageId") public Long previousMessageId() { return previousMessageId; }
    @JsonProperty("role") public String role() { return role; }
    @JsonProperty("status") public String status() { return status; }
    @JsonProperty("content") public String content() { return content; }
    @JsonProperty("createdAt") public LocalDateTime createdAt() { return createdAt; }
    @JsonProperty("completedAt") public LocalDateTime completedAt() { return completedAt; }
}
