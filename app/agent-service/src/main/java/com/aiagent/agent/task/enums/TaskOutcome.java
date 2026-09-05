package com.aiagent.agent.task.enums;

/**
 * Task 的业务结果，失败和取消由 TaskStatus 表示。
 */
public enum TaskOutcome {
    /**
     * 暂时没有结论，继续排查
     */
    CONTINUE,
    /**
     * 需要用户补充信息
     */
    NEED_USER_CONFIRMATION,
    /**
     * 已解决
     */
    RESOLVED,
    /**
     * 证据不足，无法得出结论
     */
    NO_CONCLUSION
}
