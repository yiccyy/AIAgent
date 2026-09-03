package com.aiagent.agent.conversation.api;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Size;
import lombok.EqualsAndHashCode;
import lombok.ToString;

/**
 * 新建会话请求，标题可省略并在首条问题时自动生成。
 */
@EqualsAndHashCode
@ToString
public final class CreateConversationRequest {

    @Size(max = 120)
    private final String title;
    private final String mode;

    public CreateConversationRequest(String title) {
        this(title, null);
    }

    @JsonCreator
    public CreateConversationRequest(@JsonProperty("title") String title,
        @JsonProperty("mode") String mode) {
        this.title = title;
        this.mode = mode;
    }

    @JsonProperty("title")
    public String title() {
        return title;
    }

    @JsonProperty("mode")
    public String mode() {
        return mode;
    }
}
