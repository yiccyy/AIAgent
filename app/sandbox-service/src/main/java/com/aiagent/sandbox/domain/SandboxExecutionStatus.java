package com.aiagent.sandbox.domain;

import java.util.Set;

/** 沙箱任务生命周期状态。 */
public enum SandboxExecutionStatus {
    PENDING,
    RUNNING,
    SUCCESS,
    FAILED,
    TIMED_OUT,
    CANCELLED,
    REJECTED,
    UNKNOWN;

    private static final Set<SandboxExecutionStatus> TERMINAL_STATUSES = Set.of(
        SUCCESS, FAILED, TIMED_OUT, CANCELLED, REJECTED, UNKNOWN);

    /** 判断任务是否已经进入不可继续执行的最终状态。 */
    public boolean isTerminal() {
        return TERMINAL_STATUSES.contains(this);
    }
}
