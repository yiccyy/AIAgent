package com.aiagent.mcp.config.tool;

import com.aiagent.mcp.config.properties.AppProperties.SandboxClientProperties;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** 使用独立、具名、有界线程池隔离沙箱服务阻塞调用。 */
public class SandboxClientExecutor implements AutoCloseable {

    private final ThreadPoolExecutor executor;
    private final Duration maxQueueWait;
    private final Duration shutdownTimeout;
    private final Timer queueWaitTimer;

    public SandboxClientExecutor(SandboxClientProperties properties, MeterRegistry meterRegistry) {
        this.maxQueueWait = properties.getMaxQueueWait();
        this.shutdownTimeout = properties.getShutdownTimeout();
        this.queueWaitTimer = Timer.builder("app.mcp.sandbox.queue.wait")
            .description("沙箱服务调用在线程池中的排队时间").register(meterRegistry);
        Counter rejectedCounter = Counter.builder("app.mcp.sandbox.rejected")
            .description("沙箱服务调用被本地线程池拒绝的数量").register(meterRegistry);
        ThreadPoolExecutor.AbortPolicy abortPolicy = new ThreadPoolExecutor.AbortPolicy();
        this.executor = new ThreadPoolExecutor(properties.getWorkerCount(), properties.getWorkerCount(),
            0L, TimeUnit.MILLISECONDS, properties.getQueueCapacity() == 0
            ? new SynchronousQueue<>() : new ArrayBlockingQueue<>(properties.getQueueCapacity()),
            threadFactory(), (task, currentExecutor) -> {
                rejectedCounter.increment();
                abortPolicy.rejectedExecution(task, currentExecutor);
            });
        Gauge.builder("app.mcp.sandbox.active", executor, ThreadPoolExecutor::getActiveCount)
            .description("正在调用沙箱服务的线程数").register(meterRegistry);
        Gauge.builder("app.mcp.sandbox.queue.size", executor, value -> value.getQueue().size())
            .description("等待调用沙箱服务的任务数").register(meterRegistry);
    }

    /** 在线程池中完成整个提交和等待过程，拒绝会原样交给 MCP 统一错误转换。 */
    public <T> T executeAndWait(Supplier<T> supplier) {
        long submittedNanos = System.nanoTime();
        Future<T> future = executor.submit(() -> {
            long queueWaitNanos = System.nanoTime() - submittedNanos;
            queueWaitTimer.record(queueWaitNanos, TimeUnit.NANOSECONDS);
            if (queueWaitNanos > maxQueueWait.toNanos()) {
                throw new java.util.concurrent.RejectedExecutionException("沙箱服务调用排队超时");
            }
            return supplier.get();
        });
        try {
            return future.get();
        } catch (InterruptedException exception) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待沙箱服务结果时被中断", exception);
        } catch (ExecutionException exception) {
            if (exception.getCause() instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IllegalStateException("沙箱服务调用失败", exception.getCause());
        }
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
        return runnable -> new Thread(runnable, "mcp-sandbox-client-" + sequence.incrementAndGet());
    }
}
