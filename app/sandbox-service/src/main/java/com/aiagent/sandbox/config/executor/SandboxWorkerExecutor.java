package com.aiagent.sandbox.config.executor;

import com.aiagent.sandbox.config.properties.AppProperties.SandboxWorkerProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;

/** 使用具名、固定大小且无等待队列的线程池隔离容器执行。 */
@Slf4j
public class SandboxWorkerExecutor implements AutoCloseable {

    private static final String THREAD_NAME_PREFIX = "sandbox-worker-";

    private final ThreadPoolExecutor executor;
    private final SandboxWorkerProperties properties;
    private final Counter rejectedCounter;

    public SandboxWorkerExecutor(SandboxWorkerProperties properties, MeterRegistry meterRegistry) {
        this.properties = properties;
        this.rejectedCounter = Counter.builder("app.sandbox.worker.rejected")
            .description("沙箱工作线程拒绝的任务数量").register(meterRegistry);
        this.executor = createExecutor(properties.getWorkerCount());
        Gauge.builder("app.sandbox.worker.active", executor, ThreadPoolExecutor::getActiveCount)
            .description("当前正在运行的沙箱任务数").register(meterRegistry);
    }

    /** 只在存在空闲工作线程时接收任务，数据库中的 PENDING 记录承担等待队列职责。 */
    public boolean tryExecute(Runnable task) {
        try {
            executor.execute(task);
            return true;
        } catch (RejectedExecutionException exception) {
            rejectedCounter.increment();
            return false;
        }
    }

    /** 返回当前空闲槽位，调度器据此限制单次数据库领取数量。 */
    public int availableSlots() {
        return Math.max(0, executor.getMaximumPoolSize() - executor.getActiveCount());
    }

    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(properties.getShutdownTimeout().toMillis(), TimeUnit.MILLISECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException exception) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private ThreadPoolExecutor createExecutor(int workerCount) {
        return new ThreadPoolExecutor(workerCount, workerCount, 0L, TimeUnit.MILLISECONDS,
            new SynchronousQueue<>(), createThreadFactory(), new ThreadPoolExecutor.AbortPolicy());
    }

    private ThreadFactory createThreadFactory() {
        AtomicInteger sequence = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, THREAD_NAME_PREFIX + sequence.incrementAndGet());
            thread.setUncaughtExceptionHandler((current, exception) ->
                log.error("沙箱工作线程发生未处理异常，thread={}", current.getName(), exception));
            return thread;
        };
    }
}
