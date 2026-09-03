package com.aiagent.agent.task.api;

import com.aiagent.agent.task.entity.AgentTaskEntity;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 会话历史中的任务执行摘要，不包含模型内部思维内容。
 */
public final class TaskSummaryResponse {

    private final String taskId;
    private final String status;
    private final long elapsedMillis;
    private final List<String> stages;

    public TaskSummaryResponse(String taskId, String status, long elapsedMillis, List<String> stages) {
        this.taskId = taskId;
        this.status = status;
        this.elapsedMillis = elapsedMillis;
        this.stages = List.copyOf(stages);
    }

    /** 1、计算服务端权威耗时；2、复制阶段快照；3、生成前端只读摘要。 */
    public static TaskSummaryResponse from(AgentTaskEntity task, List<String> stages, LocalDateTime now) {
        LocalDateTime endAt = resolveEndAt(task, now);
        long elapsedMillis = task.getStartedAt() == null
            ? 0
            : Math.max(0, Duration.between(task.getStartedAt(), endAt).toMillis());
        return new TaskSummaryResponse(task.getId(), task.getStatus(), elapsedMillis, stages);
    }

    /**
     * 运行中任务使用当前时间，已结束任务优先使用终态时间，避免历史耗时继续增长。
     */
    private static LocalDateTime resolveEndAt(AgentTaskEntity task, LocalDateTime now) {
        if ("RUNNING".equals(task.getStatus())) {
            return now;
        }
        if (task.getCompletedAt() != null) {
            return task.getCompletedAt();
        }
        return task.getUpdatedAt() == null ? now : task.getUpdatedAt();
    }

    @JsonProperty("taskId") public String taskId() { return taskId; }
    @JsonProperty("status") public String status() { return status; }
    @JsonProperty("elapsedMillis") public long elapsedMillis() { return elapsedMillis; }
    @JsonProperty("stages") public List<String> stages() { return stages; }
}
