package com.aiagent.agent.task.api;

import lombok.AllArgsConstructor;
import lombok.Getter;

/** 任务状态轻量响应，供页面断线期间定期核对数据库终态。 */
@Getter
@AllArgsConstructor
public class TaskStatusResponse {

    private final String taskId;
    private final String status;
}
