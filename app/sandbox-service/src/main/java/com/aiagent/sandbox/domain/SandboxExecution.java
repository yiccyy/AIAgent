package com.aiagent.sandbox.domain;

import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

/** 沙箱任务持久化对象，保存恢复执行所需的完整事实。 */
@Getter
@Setter
public class SandboxExecution {

    private String executionId;
    private String tenantId;
    private String idempotencyKey;
    private String requestHash;
    private SandboxLanguage language;
    private String sourceCode;
    private int timeoutSeconds;
    private SandboxExecutionStatus status;
    private String runtimeResourceName;
    private Integer exitCode;
    private String standardOutput;
    private String standardError;
    private String failureReason;
    private boolean cancelRequested;
    private boolean runtimeResourceRemoved;
    private String workerId;
    private Instant leaseUntil;
    private Instant createdAt;
    private Instant startedAt;
    private Instant finishedAt;
}
