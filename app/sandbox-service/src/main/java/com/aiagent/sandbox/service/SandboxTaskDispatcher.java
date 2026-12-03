package com.aiagent.sandbox.service;

import com.aiagent.sandbox.config.executor.SandboxWorkerExecutor;
import com.aiagent.sandbox.config.properties.AppProperties.SandboxWorkerProperties;
import com.aiagent.sandbox.domain.SandboxExecution;
import com.aiagent.sandbox.domain.SandboxExecutionStatus;
import com.aiagent.sandbox.domain.SandboxRunResult;
import com.aiagent.sandbox.repository.SandboxExecutionRepository;
import com.aiagent.sandbox.runtime.SandboxRuntime;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 从数据库任务队列领取任务，并在独立工作线程中驱动沙箱进入最终状态。 */
@Slf4j
@Component
public class SandboxTaskDispatcher {

    private final String workerId = UUID.randomUUID().toString();
    private final SandboxExecutionRepository repository;
    private final SandboxRuntime sandboxRuntime;
    private final SandboxWorkerExecutor workerExecutor;
    private final SandboxWorkerProperties properties;
    private final Timer executionTimer;
    private final Counter unknownCounter;
    private final AtomicLong pendingTaskCount = new AtomicLong();

    public SandboxTaskDispatcher(SandboxExecutionRepository repository,
        SandboxRuntime sandboxRuntime,
        SandboxWorkerExecutor workerExecutor, SandboxWorkerProperties properties,
        MeterRegistry meterRegistry) {
        this.repository = repository;
        this.sandboxRuntime = sandboxRuntime;
        this.workerExecutor = workerExecutor;
        this.properties = properties;
        this.executionTimer = Timer.builder("app.sandbox.execution.duration")
            .description("沙箱任务从工作线程开始到结果持久化的耗时").register(meterRegistry);
        this.unknownCounter = Counter.builder("app.sandbox.execution.unknown")
            .description("无法确认最终执行结果的沙箱任务数").register(meterRegistry);
        Gauge.builder("app.sandbox.execution.pending", pendingTaskCount, AtomicLong::get)
            .description("数据库任务队列中等待执行的沙箱任务数").register(meterRegistry);
    }

    /**
     * 1、按本地空闲槽位领取任务；2、拒绝时立即释放租约；
     * 3、禁止实例内形成第二层队列。
     */
    @Scheduled(fixedDelayString = "${app.sandbox-worker.scan-interval:200ms}")
    public void dispatch() {
        pendingTaskCount.set(repository.countWaiting());
        if (!sandboxRuntime.isAvailable()) {
            return;
        }
        int availableSlots = workerExecutor.availableSlots();
        for (int index = 0; index < availableSlots; index++) {
            SandboxExecution execution = repository.claimNext(workerId, properties.getLeaseDuration())
                .orElse(null);
            if (execution == null) {
                return;
            }
            if (!workerExecutor.tryExecute(() -> execute(execution))) {
                repository.releaseLease(execution.getExecutionId(), workerId);
                return;
            }
        }
    }

    /**
     * 清理已经持久化最终结果但尚未删除的容器，覆盖结果落库后进程退出的故障窗口。
     */
    @Scheduled(fixedDelay = 5000)
    public void cleanupFinishedContainers() {
        if (workerExecutor.availableSlots() == 0 || !sandboxRuntime.isAvailable()) {
            return;
        }
        repository.findCleanupCandidates(10).stream().findFirst().ifPresent(execution ->
            workerExecutor.tryExecute(() -> cleanup(execution)));
    }

    /**
     * 1、续租并观察取消；2、运行或接管确定名称的资源；
     * 3、先落结果再清理运行资源。
     */
    private void execute(SandboxExecution execution) {
        long startedNanos = System.nanoTime();
        try {
            SandboxRunResult result = sandboxRuntime.execute(execution,
                () -> renewLease(execution),
                () -> repository.isCancelRequested(execution.getExecutionId()));
            if (result.getStatus() == SandboxExecutionStatus.UNKNOWN) {
                unknownCounter.increment();
            }
            boolean completed = repository.complete(execution.getExecutionId(), workerId, result);
            if (completed) {
                cleanup(execution);
            }
        } catch (RuntimeException exception) {
            persistUnknown(execution, exception);
        } finally {
            executionTimer.record(System.nanoTime() - startedNanos, TimeUnit.NANOSECONDS);
        }
    }

    private void renewLease(SandboxExecution execution) {
        boolean renewed = repository.renewLease(execution.getExecutionId(), workerId,
            properties.getLeaseDuration());
        if (!renewed) {
            throw new IllegalStateException("沙箱任务租约已经失效");
        }
    }

    private void persistUnknown(SandboxExecution execution, RuntimeException exception) {
        unknownCounter.increment();
        SandboxRunResult result = new SandboxRunResult(
            SandboxExecutionStatus.UNKNOWN, null, null, null, "沙箱执行结果无法确认");
        repository.complete(execution.getExecutionId(), workerId, result);
        log.error("沙箱任务执行结果无法确认，executionId={}", execution.getExecutionId(), exception);
    }

    private void cleanup(SandboxExecution execution) {
        try {
            sandboxRuntime.cleanup(execution.getRuntimeResourceName());
            repository.markRuntimeResourceRemoved(execution.getExecutionId());
        } catch (RuntimeException exception) {
            log.warn("沙箱容器清理失败，将由后续扫描重试，executionId={}",
                execution.getExecutionId(), exception);
        }
    }
}
