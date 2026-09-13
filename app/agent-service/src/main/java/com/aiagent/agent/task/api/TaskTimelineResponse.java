package com.aiagent.agent.task.api;

import java.util.List;
import lombok.Getter;

/**
 * 任务过程详情，只返回面向用户的阶段和工具摘要，
 * 不暴露模型内部思维和原始工具结果。
 */
@Getter
public final class TaskTimelineResponse {

    private final String taskId;
    private final String status;
    private final long elapsedMillis;
    /** 时间线对应的思考耗时，生成回答阶段不计入该数值。 */
    private final long thinkingElapsedMillis;
    private final List<TaskTimelineStepResponse> steps;

    /** 复制不可变步骤快照，避免查询结果被调用方修改。 */
    public TaskTimelineResponse(String taskId, String status, long elapsedMillis,
        List<TaskTimelineStepResponse> steps) {
        this(taskId, status, elapsedMillis, elapsedMillis, steps);
    }

    /** 创建包含总耗时和思考耗时的时间线，生成回答阶段不计入思考耗时。 */
    public TaskTimelineResponse(String taskId, String status, long elapsedMillis, long thinkingElapsedMillis,
        List<TaskTimelineStepResponse> steps) {
        this.taskId = taskId;
        this.status = status;
        this.elapsedMillis = elapsedMillis;
        this.thinkingElapsedMillis = Math.min(elapsedMillis, Math.max(0, thinkingElapsedMillis));
        this.steps = List.copyOf(steps);
    }
}
