package com.aiagent.sandbox.repository;

import com.aiagent.sandbox.domain.SandboxExecution;
import com.aiagent.sandbox.domain.SandboxRunResult;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/** 沙箱任务存储边界；任务表同时承担持久化工作队列职责。 */
public interface SandboxExecutionRepository {

    SandboxExecution createOrGet(SandboxExecution execution);

    Optional<SandboxExecution> findById(String executionId);

    long countWaiting();

    Optional<SandboxExecution> claimNext(String workerId, Duration leaseDuration);

    boolean renewLease(String executionId, String workerId, Duration leaseDuration);

    void releaseLease(String executionId, String workerId);

    boolean isCancelRequested(String executionId);

    SandboxExecution requestCancel(String executionId);

    boolean complete(String executionId, String workerId, SandboxRunResult result);

    List<SandboxExecution> findCleanupCandidates(int limit);

    void markRuntimeResourceRemoved(String executionId);
}
