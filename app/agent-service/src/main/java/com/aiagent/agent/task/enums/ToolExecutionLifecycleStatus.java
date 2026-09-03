package com.aiagent.agent.task.enums;

/**
 * MySQL 工具执行记录的生命周期状态。
 */
public enum ToolExecutionLifecycleStatus {

    /** 已创建记录，尚未发起工具调用。 */
    PENDING,

    /** 已进入执行阶段，正在等待本地执行槽或 MCP 返回结果。 */
    RUNNING,

    /** 工具成功返回，并已完成结果持久化。 */
    SUCCEEDED,

    /** 工具已明确返回业务或系统失败。 */
    FAILED,

    /** 工具调用超过配置的超时时间。 */
    TIMEOUT,

    /** 因权限、参数、工具定义或调用次数校验失败，工具未执行。 */
    REJECTED,

    /** 因任务取消，工具调用未完成。 */
    CANCELLED,

    /** 工具可能已经执行，但 Agent 无法确认最终结果。 */
    UNKNOWN
}
