package com.aiagent.agent.task.api;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import lombok.EqualsAndHashCode;
import lombok.ToString;

/**
 * 新任务只接收当前问题和上一条助手消息，不允许客户端上传完整历史。
 */
@EqualsAndHashCode
@ToString
public final class CreateTaskRequest {

    @NotBlank
    @Size(max = 32000)
    private final String content;
    private final Long previousAssistantMessageId;
    private final String queryTimezone;
    private final LocalDateTime queryStartAt;
    private final LocalDateTime queryEndAt;
    private final String problemAction;
    /** 客户端提交时看到的问题标识，用于阻止页面切换后消息落到错误问题。 */
    private final String currentProblemId;

    public CreateTaskRequest(@JsonProperty("content") String content,
        @JsonProperty("previousAssistantMessageId") Long previousAssistantMessageId) {
        this(content, previousAssistantMessageId, null, null, null, null, null);
    }

    public CreateTaskRequest(@JsonProperty("content") String content,
        @JsonProperty("previousAssistantMessageId") Long previousAssistantMessageId,
        @JsonProperty("queryTimezone") String queryTimezone,
        @JsonProperty("queryStartAt") LocalDateTime queryStartAt,
        @JsonProperty("queryEndAt") LocalDateTime queryEndAt) {
        this(content, previousAssistantMessageId, queryTimezone, queryStartAt, queryEndAt, null, null);
    }

    public CreateTaskRequest(@JsonProperty("content") String content,
        @JsonProperty("previousAssistantMessageId") Long previousAssistantMessageId,
        @JsonProperty("queryTimezone") String queryTimezone,
        @JsonProperty("queryStartAt") LocalDateTime queryStartAt,
        @JsonProperty("queryEndAt") LocalDateTime queryEndAt,
        @JsonProperty("problemAction") String problemAction) {
        this(content, previousAssistantMessageId, queryTimezone, queryStartAt, queryEndAt, problemAction, null);
    }

    @JsonCreator
    public CreateTaskRequest(@JsonProperty("content") String content,
        @JsonProperty("previousAssistantMessageId") Long previousAssistantMessageId,
        @JsonProperty("queryTimezone") String queryTimezone,
        @JsonProperty("queryStartAt") LocalDateTime queryStartAt,
        @JsonProperty("queryEndAt") LocalDateTime queryEndAt,
        @JsonProperty("problemAction") String problemAction,
        @JsonProperty("currentProblemId") String currentProblemId) {
        this.content = content;
        this.previousAssistantMessageId = previousAssistantMessageId;
        this.queryTimezone = queryTimezone;
        this.queryStartAt = queryStartAt;
        this.queryEndAt = queryEndAt;
        this.problemAction = problemAction;
        this.currentProblemId = currentProblemId;
    }

    @JsonProperty("content")
    public String content() {
        return content;
    }

    @JsonProperty("previousAssistantMessageId")
    public Long previousAssistantMessageId() {
        return previousAssistantMessageId;
    }

    public String queryTimezone() {
        return queryTimezone;
    }

    public LocalDateTime queryStartAt() {
        return queryStartAt;
    }

    public LocalDateTime queryEndAt() {
        return queryEndAt;
    }

    public String problemAction() {
        return problemAction;
    }

    public String currentProblemId() {
        return currentProblemId;
    }
}
