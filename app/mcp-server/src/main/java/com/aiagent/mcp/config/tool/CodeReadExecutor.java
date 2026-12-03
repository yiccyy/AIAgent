package com.aiagent.mcp.config.tool;

import com.aiagent.mcp.config.properties.AppProperties.CodeReadProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** 使用独立、具名、有界线程池隔离代码平台和仓库读取阻塞调用。 */
public class CodeReadExecutor implements AutoCloseable {

    private final ThreadPoolExecutor executor;
    private final Duration maxQueueWait;
    private final Duration operationTimeout;
    private final Duration shutdownTimeout;
    private final Timer queueWaitTimer;

    public CodeReadExecutor(CodeReadProperties properties, MeterRegistry meterRegistry) {
        this.maxQueueWait = properties.getMaxQueueWait();
        this.operationTimeout = properties.getOperationTimeout();
        this.shutdownTimeout = properties.getShutdownTimeout();
        this.queueWaitTimer = Timer.builder("app.mcp.code.read.queue.wait")
            .description("代码读取任务在线程池中的排队时间").register(meterRegistry);
        this.executor = createExecutor(properties, meterRegistry);
    }

    /** 执行步骤：1、提交有界线程池；2、限制排队时间；3、限制整体完成时间。 */
    public <T> T executeAndWait(Supplier<T> supplier) {
        long submittedNanos = System.nanoTime();
        Future<T> future = executor.submit(() -> executeAfterQueueWait(supplier, submittedNanos));
        try {
            return future.get(operationTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException exception) {
            future.cancel(true);
            throw new CodeReadTimeoutException("代码读取执行超时", exception);
        } catch (InterruptedException exception) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待代码读取结果时被中断", exception);
        } catch (ExecutionException exception) {
            throw unwrap(exception);
        }
    }

    private <T> T executeAfterQueueWait(Supplier<T> supplier, long submittedNanos) {
        long queueWaitNanos = System.nanoTime() - submittedNanos;
        queueWaitTimer.record(queueWaitNanos, TimeUnit.NANOSECONDS);
        if (queueWaitNanos > maxQueueWait.toNanos()) {
            throw new java.util.concurrent.RejectedExecutionException("代码读取任务排队超时");
        }
        return supplier.get();
    }

    private ThreadPoolExecutor createExecutor(CodeReadProperties properties, MeterRegistry meterRegistry) {
        Counter rejectedCounter = Counter.builder("app.mcp.code.read.rejected")
            .description("代码读取任务被本地线程池拒绝的数量").register(meterRegistry);
        ThreadPoolExecutor.AbortPolicy abortPolicy = new ThreadPoolExecutor.AbortPolicy();
        ThreadPoolExecutor result = new ThreadPoolExecutor(properties.getWorkerCount(), properties.getWorkerCount(),
            0L, TimeUnit.MILLISECONDS, properties.getQueueCapacity() == 0
            ? new SynchronousQueue<>() : new ArrayBlockingQueue<>(properties.getQueueCapacity()), threadFactory(),
            (task, currentExecutor) -> {
                rejectedCounter.increment();
                abortPolicy.rejectedExecution(task, currentExecutor);
            });
        Gauge.builder("app.mcp.code.read.active", result, ThreadPoolExecutor::getActiveCount)
            .description("正在执行的代码读取任务数").register(meterRegistry);
        Gauge.builder("app.mcp.code.read.queue.size", result, value -> value.getQueue().size())
            .description("等待执行的代码读取任务数").register(meterRegistry);
        return result;
    }

    private RuntimeException unwrap(ExecutionException exception) {
        if (exception.getCause() instanceof RuntimeException runtimeException) {
            return runtimeException;
        }
        return new IllegalStateException("代码读取任务执行失败", exception.getCause());
    }

    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(shutdownTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException exception) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private ThreadFactory threadFactory() {
        AtomicInteger sequence = new AtomicInteger();
        return runnable -> new Thread(runnable, "mcp-code-read-" + sequence.incrementAndGet());
    }
}
