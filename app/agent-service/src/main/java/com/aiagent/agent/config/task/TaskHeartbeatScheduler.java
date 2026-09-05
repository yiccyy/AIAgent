package com.aiagent.agent.config.task;

import com.aiagent.agent.config.properties.AppProperties.AgentTaskProperties;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/** 任务心跳专用调度器，隔离心跳续租和 Agent 主循环的线程资源。 */
@Slf4j
public class TaskHeartbeatScheduler implements AutoCloseable {

    private static final String THREAD_NAME_PREFIX = "agent-task-heartbeat-";

    private final ScheduledThreadPoolExecutor executor;
    private final Scheduler scheduler;
    private final Duration shutdownTimeout;

    /**
     * 创建心跳调度器。
     *
     * <p>创建步骤：1、按 Agent 最大运行线程数创建独立定时线程池；2、注册容量指标；
     * 3、包装为 Reactor 调度器。</p>
     *
     * <p>为什么复用任务工作线程数作为上限：本实例同时运行的任务数不会超过该值，
     * 这样每个运行任务都有独立的心跳执行容量，又不会引入无依据的新并发配置。</p>
     */
    public TaskHeartbeatScheduler(AgentTaskProperties properties, MeterRegistry meterRegistry) {
        this.shutdownTimeout = properties.getShutdownTimeout();
        Counter rejectedCounter = Counter.builder("agent.task.heartbeat.rejected")
            .description("任务心跳线程池拒绝的刷新任务数量").register(meterRegistry);
        this.executor = new ScheduledThreadPoolExecutor(properties.getWorkerCount(),
            createThreadFactory(), (task, currentExecutor) -> {
                rejectedCounter.increment();
                throw new java.util.concurrent.RejectedExecutionException("任务心跳线程池已关闭");
            });
        this.executor.setRemoveOnCancelPolicy(true);
        registerCapacityGauges(meterRegistry);
        this.scheduler = Schedulers.fromExecutorService(executor, "task-heartbeat");
    }

    /** 返回任务心跳专用 Reactor 调度器。 */
    public Scheduler scheduler() {
        return scheduler;
    }

    /** 关闭心跳资源，避免服务停机后仍继续刷新任务租约。 */
    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(shutdownTimeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)) {
                executor.shutdownNow();
                log.warn("任务心跳线程池优雅停机超时，已中断剩余刷新任务");
            }
        } catch (InterruptedException exception) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
            log.warn("任务心跳线程池停机等待被中断", exception);
        } finally {
            scheduler.dispose();
        }
    }

    /** 创建可识别任务心跳来源的线程。 */
    private ThreadFactory createThreadFactory() {
        AtomicInteger sequence = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, THREAD_NAME_PREFIX + sequence.incrementAndGet());
            thread.setUncaughtExceptionHandler((currentThread, exception) -> log.error(
                "任务心跳线程发生未处理异常，thread={}", currentThread.getName(), exception));
            return thread;
        };
    }

    /** 暴露心跳线程池活跃数、队列深度和完成数，便于发现续租阻塞。 */
    private void registerCapacityGauges(MeterRegistry meterRegistry) {
        Gauge.builder("agent.task.heartbeat.active", executor, ScheduledThreadPoolExecutor::getActiveCount)
            .description("当前执行任务心跳刷新的线程数").register(meterRegistry);
        Gauge.builder("agent.task.heartbeat.queue.size", executor, value -> value.getQueue().size())
            .description("当前等待任务心跳刷新的数量").register(meterRegistry);
        Gauge.builder("agent.task.heartbeat.completed", executor, ScheduledThreadPoolExecutor::getCompletedTaskCount)
            .description("任务心跳线程池累计完成刷新数").register(meterRegistry);
    }
}
