package com.aiagent.agent.task.enums;

/**
 * Agent 运行过程中的关键事件类型。
 */
public enum AgentEventType {

    /** 创建一个可能原因。 */
    REASON_CREATED,

    /** 更新可能原因状态。 */
    REASON_STATUS_CHANGED,

    /** 创建工具执行记录。 */
    TOOL_CREATED,

    /** 工具开始执行。 */
    TOOL_STARTED,

    /** 工具执行成功。 */
    TOOL_SUCCEEDED,

    /** 工具执行失败。 */
    TOOL_FAILED,

    /** 创建一条证据。 */
    EVIDENCE_CREATED,

    /** 最终原因校验通过并写入任务。 */
    FINAL_REASON_ACCEPTED,

    /** 对外任务事件的可靠发布载荷。 */
    TASK_EVENT
}
