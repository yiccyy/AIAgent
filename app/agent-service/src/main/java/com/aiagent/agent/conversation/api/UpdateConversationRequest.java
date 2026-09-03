package com.aiagent.agent.conversation.api;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Size;
import lombok.EqualsAndHashCode;
import lombok.ToString;

/**
 * 会话名称与归档状态更新请求。
 */
@EqualsAndHashCode
@ToString
public final class UpdateConversationRequest {

    @Size(max = 120)
    private final String title;
    private final Boolean archived;

    @JsonCreator
    public UpdateConversationRequest(@JsonProperty("title") String title,
        @JsonProperty("archived") Boolean archived) {
        this.title = title;
        this.archived = archived;
    }

    @JsonProperty("title")
    public String title() { return title; }

    @JsonProperty("archived")
    public Boolean archived() { return archived; }
}
