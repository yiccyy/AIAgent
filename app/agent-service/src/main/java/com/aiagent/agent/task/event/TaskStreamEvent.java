package com.aiagent.agent.task.event;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.EqualsAndHashCode;
import lombok.ToString;

/**
 * 带 Redis Stream 事件 ID 的任务事件。
 */
@EqualsAndHashCode
@ToString
public final class TaskStreamEvent {

    private final String id;
    private final AgentTaskEvent event;

    public TaskStreamEvent(String id, AgentTaskEvent event) {
        this.id = id;
        this.event = event;
    }

    @JsonProperty("id")
    public String id() {
        return id;
    }

    @JsonProperty("event")
    public AgentTaskEvent event() {
        return event;
    }
}
