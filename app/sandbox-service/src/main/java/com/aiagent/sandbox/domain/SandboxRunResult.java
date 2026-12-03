package com.aiagent.sandbox.domain;

import lombok.Getter;

/** 容器运行结果；持久化成功后才能清理对应容器。 */
@Getter
public class SandboxRunResult {

    private final SandboxExecutionStatus status;
    private final Integer exitCode;
    private final String standardOutput;
    private final String standardError;
    private final String failureReason;

    public SandboxRunResult(SandboxExecutionStatus status, Integer exitCode, String standardOutput,
        String standardError, String failureReason) {
        this.status = status;
        this.exitCode = exitCode;
        this.standardOutput = standardOutput;
        this.standardError = standardError;
        this.failureReason = failureReason;
    }
}
