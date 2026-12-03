package com.aiagent.mcp.config.tool;

import com.aiagent.mcp.config.properties.McpDatabaseProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/** 使用独立、具名、有界线程池隔离 MCP 工具执行记录的阻塞数据库调用。 */
@Component
public class McpDatabaseExecutor implements AutoCloseable {

    private final ThreadPoolExecutor executor;
    private final Duration maxQueueWait;
    private final Duration shutdownTimeout;
    private final Timer queueWaitTimer;
    private final Timer executionTimer;
    private final Counter queueExpiredCounter;
    private final AtomicInteger threadSequence = new AtomicInteger();

    /** 根据连接池容量和本地并发预算创建可观测的数据库执行线程池。 */
    public McpDatabaseExecutor(McpDatabaseProperties properties, MeterRegistry meterRegistry) {
        this.maxQueueWait = properties.getMaxQueueWait();
        this.shutdownTimeout = properties.getShutdownTimeout();
        this.queueWaitTimer = Timer.builder("app.mcp.database.queue.wait")
            .description("MCP 数据库操作排队耗时").register(meterRegistry);
        this.executionTimer = Timer.builder("app.mcp.database.execution")
            .description("MCP 数据库操作执行耗时").register(meterRegistry);
        this.queueExpiredCounter = Counter.builder("app.mcp.database.queue.expired")
            .description("MCP 数据库操作排队超时次数").register(meterRegistry);
        Counter rejectedCounter = Counter.builder("app.mcp.database.rejected")
            .description("MCP 数据库线程池拒绝次数").register(meterRegistry);
        ThreadPoolExecutor.AbortPolicy abortPolicy = new ThreadPoolExecutor.AbortPolicy();
        this.executor = new ThreadPoolExecutor(properties.getWorkerCount(), properties.getWorkerCount(),
            0L, TimeUnit.MILLISECONDS, properties.getQueueCapacity() == 0
            ? new SynchronousQueue<>() : new ArrayBlockingQueue<>(properties.getQueueCapacity()),
            runnable -> new Thread(runnable, threadName()), (task, currentExecutor) -> {
                rejectedCounter.increment();
                abortPolicy.rejectedExecution(task, currentExecutor);
            });
        Gauge.builder("app.mcp.database.active", executor, ThreadPoolExecutor::getActiveCount)
            .description("MCP 数据库工作线程活跃数").register(meterRegistry);
        Gauge.builder("app.mcp.database.queue.size", executor, value -> value.getQueue().size())
            .description("MCP 数据库等待队列深度").register(meterRegistry);
    }

    /** 提交短时数据库操作，超出线程池容量或排队预算时明确拒绝。 */
    public <T> T executeAndWait(Supplier<T> operation) {
        long submittedNanos = System.nanoTime();
        Future<T> future = executor.submit(() -> {
            long queueWaitNanos = System.nanoTime() - submittedNanos;
            queueWaitTimer.record(queueWaitNanos, TimeUnit.NANOSECONDS);
            if (queueWaitNanos > maxQueueWait.toNanos()) {
                queueExpiredCounter.increment();
                throw new RejectedExecutionException("MCP 数据库操作排队超时");
            }
            return executionTimer.record(operation::get);
        });
        try {
            return future.get();
        } catch (InterruptedException exception) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待 MCP 数据库操作时被中断", exception);
        } catch (ExecutionException exception) {
            if (exception.getCause() instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IllegalStateException("MCP 数据库操作失败", exception.getCause());
        }
    }

    /** 为数据库线程生成可识别的固定前缀名称。 */
    private String threadName() {
        return "mcp-tool-database-" + threadSequence.incrementAndGet();
    }

    /** 停机时等待已接收的数据库操作完成，超时后取消剩余操作。 */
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
}
