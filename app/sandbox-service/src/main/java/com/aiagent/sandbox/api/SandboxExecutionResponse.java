package com.aiagent.sandbox.api;

import com.aiagent.sandbox.domain.SandboxExecution;
import com.aiagent.sandbox.domain.SandboxExecutionStatus;
import java.time.Instant;
import lombok.Getter;

/** 沙箱任务状态响应，不回传源代码和内部租约信息。 */
@Getter
public class SandboxExecutionResponse {

    private final String executionId;
    private final SandboxExecutionStatus status;
    private final Integer exitCode;
    private final String standardOutput;
    private final String standardError;
    private final String failureReason;
    private final Instant createdAt;
    private final Instant startedAt;
    private final Instant finishedAt;

    public SandboxExecutionResponse(SandboxExecution execution) {
        this.executionId = execution.getExecutionId();
        this.status = execution.getStatus();
        this.exitCode = execution.getExitCode();
        this.standardOutput = execution.getStandardOutput();
        this.standardError = execution.getStandardError();
        this.failureReason = execution.getFailureReason();
        this.createdAt = execution.getCreatedAt();
        this.startedAt = execution.getStartedAt();
        this.finishedAt = execution.getFinishedAt();
    }
}
