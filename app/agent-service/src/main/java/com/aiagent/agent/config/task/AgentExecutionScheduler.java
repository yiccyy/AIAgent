package com.aiagent.agent.config.task;

import com.aiagent.agent.config.properties.AppProperties.AgentTaskProperties;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Agent 主循环专用线程池。
 *
 * <p>主循环会等待模型、数据库和工具结果，不能直接占用 HTTP 请求线程。
 * 这里使用普通 Java 线程池承载主循环，SSE 只负责把事件写回客户端。</p>
 */
@Slf4j
@Component
public class AgentExecutionScheduler implements AutoCloseable {

    private static final String THREAD_NAME_PREFIX = "agent-loop-";

    private final ThreadPoolExecutor executor;
    private final Duration maxQueueWait;
    private final Duration shutdownTimeout;
    private final Timer queueWaitTimer;
    private final Counter queueExpiredCounter;

    public AgentExecutionScheduler(AgentTaskProperties properties, MeterRegistry meterRegistry) {
        this.maxQueueWait = properties.getMaxQueueWait();
        this.shutdownTimeout = properties.getShutdownTimeout();
        this.queueWaitTimer = Timer.builder("agent.loop.queue.wait")
            .description("Agent 主循环进入工作线程前的等待时间").register(meterRegistry);
        this.queueExpiredCounter = Counter.builder("agent.loop.queue.expired")
            .description("超过最大排队时间而放弃的 Agent 主循环数量").register(meterRegistry);
        Counter rejectedCounter = Counter.builder("agent.loop.rejected")
            .description("Agent 主循环线程池拒绝的任务数量").register(meterRegistry);
        this.executor = createExecutor(properties, rejectedCounter);
        registerCapacityGauges(meterRegistry);
    }

    /** 提交一个 Agent 主循环，并在排队超过预算时主动拒绝。 */
    public Future<?> submit(Runnable task) {
        return submit(task, ignored -> { });
    }

    /** 提交 Agent 主循环，并在任务尚未开始就因排队超时失败时通知调用方收敛任务。 */
    public Future<?> submit(Runnable task, Consumer<Throwable> beforeStartFailureHandler) {
        long submittedNanos = System.nanoTime();
        return executor.submit(() -> {
            long queueWaitNanos = System.nanoTime() - submittedNanos;
            queueWaitTimer.record(queueWaitNanos, TimeUnit.NANOSECONDS);
            if (queueWaitNanos > maxQueueWait.toNanos()) {
                queueExpiredCounter.increment();
                AgentExecutionQueueTimeoutException exception = new AgentExecutionQueueTimeoutException();
                beforeStartFailureHandler.accept(exception);
                throw exception;
            }
            task.run();
        });
    }

    /** 关闭 Agent 主循环资源，优先等待在途任务，超时后中断剩余任务。 */
    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(shutdownTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
                int abandonedTaskCount = executor.shutdownNow().size();
                log.warn("Agent 主循环线程池优雅停机超时，取消剩余任务数={}", abandonedTaskCount);
            }
        } catch (InterruptedException exception) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
            log.warn("Agent 主循环线程池停机等待被中断", exception);
        }
    }

    private ThreadPoolExecutor createExecutor(AgentTaskProperties properties, Counter rejectedCounter) {
        BlockingQueue<Runnable> workQueue = properties.getQueueCapacity() == 0
            ? new SynchronousQueue<>() : new ArrayBlockingQueue<>(properties.getQueueCapacity());
        ThreadPoolExecutor.AbortPolicy abortPolicy = new ThreadPoolExecutor.AbortPolicy();
        return new ThreadPoolExecutor(properties.getWorkerCount(), properties.getWorkerCount(), 0,
            TimeUnit.MILLISECONDS, workQueue, createThreadFactory(), (task, currentExecutor) -> {
                rejectedCounter.increment();
                abortPolicy.rejectedExecution(task, currentExecutor);
            });
    }

    private ThreadFactory createThreadFactory() {
        AtomicInteger sequence = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, THREAD_NAME_PREFIX + sequence.incrementAndGet());
            thread.setUncaughtExceptionHandler((currentThread, exception) -> log.error(
                "Agent 主循环线程发生未处理异常，thread={}", currentThread.getName(), exception));
            return thread;
        };
    }

    private void registerCapacityGauges(MeterRegistry meterRegistry) {
        Gauge.builder("agent.loop.active", executor, ThreadPoolExecutor::getActiveCount)
            .description("当前执行 Agent 主循环的线程数").register(meterRegistry);
        Gauge.builder("agent.loop.queue.size", executor, value -> value.getQueue().size())
            .description("当前等待 Agent 主循环的任务数").register(meterRegistry);
        Gauge.builder("agent.loop.completed", executor, ThreadPoolExecutor::getCompletedTaskCount)
            .description("Agent 主循环累计完成任务数").register(meterRegistry);
    }

    private static final class AgentExecutionQueueTimeoutException extends RuntimeException {

        private static final long serialVersionUID = 1L;
    }
}
