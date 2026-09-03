package com.aiagent.agent.task.event;

/**
 * Agent 流式事件类型，用于让客户端明确区分文本、工具执行和任务状态。
 */
public enum AgentTaskEventType {
    TASK_STARTED("task_started"),
    STAGE_CHANGED("stage_changed"),
    CONTENT_DELTA("content_delta"),
    TOOL_CALL_STARTED("tool_call_started"),
    TOOL_CALL_COMPLETED("tool_call_completed"),
    TASK_COMPLETED("task_completed"),
    TASK_FAILED("task_failed");

    private final String eventName;

    /** 保存事件在 SSE 协议中的传输名称，保证服务端和客户端事件类型一致。 */
    AgentTaskEventType(String eventName) {
        this.eventName = eventName;
    }

    /** 返回事件的 SSE 传输名称，供响应层写入事件类型字段。 */
    public String getEventName() {
        return eventName;
    }
}
