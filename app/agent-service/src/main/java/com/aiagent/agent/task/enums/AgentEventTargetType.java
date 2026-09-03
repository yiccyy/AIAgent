package com.aiagent.agent.task.enums;

/**
 * Agent 运行事件关联的目标类型。
 */
public enum AgentEventTargetType {

    /** 事件作用于任务。 */
    TASK,

    /** 事件作用于可能原因。 */
    REASON,

    /** 事件作用于工具执行记录。 */
    TOOL,

    /** 事件作用于证据记录。 */
    EVIDENCE
}
