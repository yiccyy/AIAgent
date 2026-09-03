package com.aiagent.agent.task.api;

import com.aiagent.agent.task.event.ToolExecutionResponse;

import java.util.List;
import lombok.Getter;

/**
 * 任务时间线中的一个用户可理解阶段，可包含一个或多个底层工具调用。
 */
@Getter
public final class TaskTimelineStepResponse {

    private final String id;
    private final String title;
    private final String status;
    private final String summary;
    private final List<ToolExecutionResponse> tools;

    /** 复制工具摘要，保证接口返回对象不被外部修改。 */
    public TaskTimelineStepResponse(String id, String title, String status, String summary,
        List<ToolExecutionResponse> tools) {
        this.id = id;
        this.title = title;
        this.status = status;
        this.summary = summary;
        this.tools = List.copyOf(tools);
    }
}
