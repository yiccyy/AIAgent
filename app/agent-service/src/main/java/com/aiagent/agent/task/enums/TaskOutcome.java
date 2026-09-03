package com.aiagent.agent.task.enums;

/**
 * Task 的业务结果，失败和取消由 TaskStatus 表示。
 */
public enum TaskOutcome {
    CONTINUE,
    NEED_USER_CONFIRMATION,
    RESOLVED,
    NO_CONCLUSION
}
