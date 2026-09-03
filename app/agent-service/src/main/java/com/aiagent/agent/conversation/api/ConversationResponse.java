package com.aiagent.agent.conversation.api;

import com.aiagent.agent.conversation.entity.ConversationEntity;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.LocalDateTime;
import lombok.EqualsAndHashCode;
import lombok.ToString;

/**
 * 会话列表和详情响应。
 */
@EqualsAndHashCode
@ToString
public final class ConversationResponse {

    private final String id;
    private final String title;
    private final String status;
    private final String mode;
    private final String activeTaskId;
    private final String activeProblemId;
    private final LocalDateTime createdAt;
    private final LocalDateTime updatedAt;

    public ConversationResponse(String id, String title, String status, String mode, String activeTaskId,
        String activeProblemId, LocalDateTime createdAt, LocalDateTime updatedAt) {
        this.id = id;
        this.title = title;
        this.status = status;
        this.mode = mode;
        this.activeTaskId = activeTaskId;
        this.activeProblemId = activeProblemId;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    /** 1、读取数据库会话对象；2、只返回当前用户需要的字段。 */
    public static ConversationResponse from(ConversationEntity entity) {
        return new ConversationResponse(entity.getId(), entity.getTitle(), entity.getStatus(), entity.getMode(),
            entity.getActiveTaskId(), entity.getActiveProblemId(), entity.getCreatedAt(), entity.getUpdatedAt());
    }

    @JsonProperty("id") public String id() { return id; }
    @JsonProperty("title") public String title() { return title; }
    @JsonProperty("status") public String status() { return status; }
    @JsonProperty("mode") public String mode() { return mode; }
    @JsonProperty("activeTaskId") public String activeTaskId() { return activeTaskId; }
    @JsonProperty("activeProblemId") public String activeProblemId() { return activeProblemId; }
    @JsonProperty("createdAt") public LocalDateTime createdAt() { return createdAt; }
    @JsonProperty("updatedAt") public LocalDateTime updatedAt() { return updatedAt; }
}
