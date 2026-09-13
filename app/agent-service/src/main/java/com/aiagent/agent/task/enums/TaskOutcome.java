package com.aiagent.agent.task.enums;

/**
 * Task 的业务结果，失败和取消由 TaskStatus 表示。
 */
public enum TaskOutcome {
    /**
     * 本轮对话结束，但同一个 Problem 还没解决，下一次用户输入可以继续排查。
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
     * 本次排查无法确认根因
     */
    UNABLE_TO_CONFIRM
}
