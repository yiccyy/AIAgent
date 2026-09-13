package com.aiagent.agent.task.api;

import com.aiagent.agent.task.entity.AgentTaskEntity;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 会话历史中的任务执行摘要，不包含模型内部思维内容。
 */
public final class TaskSummaryResponse {

    private final String taskId;
    private final String status;
    private final long elapsedMillis;
    /** 首次进入回答生成阶段前的思考耗时，不包含生成回答的等待时间。 */
    private final long thinkingElapsedMillis;
    private final List<String> stages;

    public TaskSummaryResponse(String taskId, String status, long elapsedMillis, List<String> stages) {
        this(taskId, status, elapsedMillis, elapsedMillis, stages);
    }

    public TaskSummaryResponse(String taskId, String status, long elapsedMillis, long thinkingElapsedMillis,
        List<String> stages) {
        this.taskId = taskId;
        this.status = status;
        this.elapsedMillis = elapsedMillis;
        this.thinkingElapsedMillis = Math.min(elapsedMillis, Math.max(0, thinkingElapsedMillis));
        this.stages = List.copyOf(stages);
    }

    /** 1、计算服务端权威耗时；2、复制阶段快照；3、生成前端只读摘要。 */
    public static TaskSummaryResponse from(AgentTaskEntity task, List<String> stages, Instant now) {
        return from(task, stages, now, resolveElapsedMillis(task, now));
    }

    /**
     * 1、接收任务总耗时和思考耗时；2、限制思考耗时不超过总耗时；3、生成历史摘要。
     */
    public static TaskSummaryResponse from(AgentTaskEntity task, List<String> stages, Instant now,
        long thinkingElapsedMillis) {
        long elapsedMillis = resolveElapsedMillis(task, now);
        return new TaskSummaryResponse(task.getId(), task.getStatus(), elapsedMillis, thinkingElapsedMillis, stages);
    }

    /** 计算服务端权威总耗时，运行中任务使用当前时间，终态任务固定在完成时间。 */
    public static long resolveElapsedMillis(AgentTaskEntity task, Instant now) {
        Instant endAt = resolveEndAt(task, now);
        return task.getStartedAt() == null
            ? 0
            : Math.max(0, Duration.between(task.getStartedAt(), endAt).toMillis());
    }

    /**
     * 运行中任务使用当前时间，已结束任务优先使用终态时间，避免历史耗时继续增长。
     */
    /** 解析总耗时终点，供查询层监控时间顺序但不改变原有计算语义。 */
    public static Instant resolveEndAt(AgentTaskEntity task, Instant now) {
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
    @JsonProperty("thinkingElapsedMillis") public long thinkingElapsedMillis() { return thinkingElapsedMillis; }
    @JsonProperty("stages") public List<String> stages() { return stages; }
}
