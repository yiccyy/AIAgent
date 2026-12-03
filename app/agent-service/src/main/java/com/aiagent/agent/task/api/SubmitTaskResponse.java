package com.aiagent.agent.task.api;

/** 返回已持久化的任务标识，供客户端独立订阅事件和查询终态。 */
public class SubmitTaskResponse {

    private final String taskId;

    public SubmitTaskResponse(String taskId) {
        this.taskId = taskId;
    }

    public String getTaskId() {
        return taskId;
    }
}
