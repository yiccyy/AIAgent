package com.aiagent.agent.config.tool;

import com.aiagent.agent.config.properties.AppProperties.McpToolRegistryProperties;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/** 使用独立、有界线程池隔离 MCP 工具列表发现，避免工具列表请求占用实际工具执行资源。 */
@Slf4j
public class McpToolDiscoveryScheduler implements AutoCloseable {

    private static final String THREAD_NAME_PREFIX = "agent-mcp-tool-discovery-";

    private final ThreadPoolExecutor executor;
    private final Scheduler scheduler;
    private final Duration maxQueueWait;
    private final Duration shutdownTimeout;
    private final Timer queueWaitTimer;
    private final Counter queueExpiredCounter;

    /** 创建步骤：1、创建固定有界线程池；2、注册容量指标；3、包装为 Reactor 调度器。 */
    public McpToolDiscoveryScheduler(McpToolRegistryProperties properties, MeterRegistry meterRegistry) {
        this.maxQueueWait = properties.getMaxQueueWait();
        this.shutdownTimeout = properties.getShutdownTimeout();
        this.queueWaitTimer = Timer.builder("app.mcp.tool.registry.discovery.queue.wait")
            .description("MCP 工具列表发现任务进入工作线程前的等待时间").register(meterRegistry);
        this.queueExpiredCounter = Counter.builder("app.mcp.tool.registry.discovery.queue.expired")
            .description("超过最大排队时间而放弃的 MCP 工具列表发现任务数量").register(meterRegistry);
        Counter rejectedCounter = Counter.builder("app.mcp.tool.registry.discovery.rejected")
            .description("MCP 工具列表发现线程池拒绝的任务数量").register(meterRegistry);
        this.executor = createExecutor(properties, rejectedCounter);
        this.scheduler = Schedulers.fromExecutorService(executor, "mcp-tool-discovery");
        registerCapacityGauges(meterRegistry);
    }

    /** 提交步骤：1、记录提交时间；2、在线程真正工作时检查排队时间；3、执行 MCP 工具列表读取。 */
    public <T> Mono<T> submitReactive(Callable<T> operation) {
        long submittedNanos = System.nanoTime();
        return Mono.fromCallable(() -> {
            long queueWaitNanos = System.nanoTime() - submittedNanos;
            queueWaitTimer.record(queueWaitNanos, TimeUnit.NANOSECONDS);
            if (queueWaitNanos > maxQueueWait.toNanos()) {
                queueExpiredCounter.increment();
                throw new DiscoveryQueueTimeoutException();
            }
            return operation.call();
        }).subscribeOn(scheduler);
    }

    /** 在线程池中执行工具发现，供 Agent 主循环读取工具列表。 */
    public <T> T submitAndWait(Callable<T> operation) {
        long submittedNanos = System.nanoTime();
        Future<T> future = executor.submit(() -> {
            long queueWaitNanos = System.nanoTime() - submittedNanos;
            queueWaitTimer.record(queueWaitNanos, TimeUnit.NANOSECONDS);
            if (queueWaitNanos > maxQueueWait.toNanos()) {
                queueExpiredCounter.increment();
                throw new DiscoveryQueueTimeoutException();
            }
            return operation.call();
        });
        try {
            return future.get();
        } catch (InterruptedException exception) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待 MCP 工具发现完成时被中断", exception);
        } catch (ExecutionException exception) {
            throw propagate(exception.getCause());
        }
    }

    /** 判断异常是否表示工具列表发现任务被本地容量保护拒绝。 */
    public boolean isCapacityUnavailable(Throwable exception) {
        return hasCause(exception, RejectedExecutionException.class)
            || hasCause(exception, DiscoveryQueueTimeoutException.class);
    }

    /** 停机步骤：1、停止接收新任务；2、等待在途任务；3、超时中断并释放调度器。 */
    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(shutdownTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
                int abandonedTaskCount = executor.shutdownNow().size();
                log.warn("MCP 工具列表发现线程池停机超时，取消剩余任务数={}", abandonedTaskCount);
            }
        } catch (InterruptedException exception) {
            int abandonedTaskCount = executor.shutdownNow().size();
            Thread.currentThread().interrupt();
            log.warn("MCP 工具列表发现线程池停机等待被中断，取消剩余任务数={}", abandonedTaskCount);
        } finally {
            scheduler.dispose();
        }
    }

    /** 创建固定工作线程和有界队列，保证工具发现不会在实例内无限堆积。 */
    private ThreadPoolExecutor createExecutor(McpToolRegistryProperties properties,
        Counter rejectedCounter) {
        BlockingQueue<Runnable> workQueue = properties.getQueueCapacity() == 0
            ? new SynchronousQueue<>() : new ArrayBlockingQueue<>(properties.getQueueCapacity());
        ThreadPoolExecutor.AbortPolicy abortPolicy = new ThreadPoolExecutor.AbortPolicy();
        return new ThreadPoolExecutor(properties.getWorkerCount(), properties.getWorkerCount(), 0,
            TimeUnit.MILLISECONDS, workQueue, createThreadFactory(), (task, currentExecutor) -> {
                rejectedCounter.increment();
                abortPolicy.rejectedExecution(task, currentExecutor);
            });
    }

    /** 创建可识别 MCP 工具列表来源的线程，并记录逃逸到线程边界的异常。 */
    private ThreadFactory createThreadFactory() {
        AtomicInteger sequence = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, THREAD_NAME_PREFIX + sequence.incrementAndGet());
            thread.setUncaughtExceptionHandler((currentThread, exception) ->
                log.error("MCP 工具列表发现线程发生未处理异常，thread={}", currentThread.getName(), exception));
            return thread;
        };
    }

    /** 暴露发现线程池活跃数、队列深度和累计完成数，支持容量告警。 */
    private void registerCapacityGauges(MeterRegistry meterRegistry) {
        Gauge.builder("app.mcp.tool.registry.discovery.active", executor, ThreadPoolExecutor::getActiveCount)
            .description("当前执行 MCP 工具列表发现的线程数量").register(meterRegistry);
        Gauge.builder("app.mcp.tool.registry.discovery.queue.size", executor,
                value -> value.getQueue().size())
            .description("当前等待 MCP 工具列表发现的任务数量").register(meterRegistry);
        Gauge.builder("app.mcp.tool.registry.discovery.completed", executor,
                ThreadPoolExecutor::getCompletedTaskCount)
            .description("MCP 工具列表发现线程池累计完成的任务数量").register(meterRegistry);
    }

    /** 沿异常原因链查找本地容量异常，避免 Reactor 包装后丢失拒绝语义。 */
    private boolean hasCause(Throwable exception, Class<? extends Throwable> expectedType) {
        Throwable current = exception;
        while (current != null) {
            if (expectedType.isInstance(current)) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private RuntimeException propagate(Throwable exception) {
        if (exception instanceof RuntimeException runtimeException) {
            return runtimeException;
        }
        return new IllegalStateException("MCP 工具发现失败", exception);
    }

    /** 表示工具列表发现任务尚未开始执行就已超过本地排队预算。 */
    private static final class DiscoveryQueueTimeoutException extends RuntimeException {

        private static final long serialVersionUID = 1L;
    }
}
