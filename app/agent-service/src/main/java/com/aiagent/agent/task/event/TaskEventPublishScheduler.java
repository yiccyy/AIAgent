package com.aiagent.agent.task.event;

import com.aiagent.agent.config.properties.AppProperties.AgentTaskProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 在独立有界线程池中发布任务事件，数据库待发布记录是队列满或实例退出后的可靠落点。
 * 容量与本实例最多可接纳的任务数一致，避免事件发布并发随客户端连接数增长。
 */
@Slf4j
@Component
public class TaskEventPublishScheduler implements AutoCloseable {

    private final ThreadPoolExecutor executor;
    private final Set<String> scheduledTasks = ConcurrentHashMap.newKeySet();
    private final Counter rejectedCounter;
    private final Timer queueWaitTimer;
    private final AgentTaskProperties taskProperties;

    /** 1、按任务执行容量创建独立线程池；2、注册排队和拒绝指标。 */
    public TaskEventPublishScheduler(AgentTaskProperties taskProperties, MeterRegistry registry) {
        this.taskProperties = taskProperties;
        int workers = taskProperties.getWorkerCount();
        int queueCapacity = Math.max(1, workers + taskProperties.getQueueCapacity());
        executor = new ThreadPoolExecutor(workers, workers, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(queueCapacity), createThreadFactory(), new ThreadPoolExecutor.AbortPolicy());
        rejectedCounter = Counter.builder("app.task.event.publish.rejected")
            .description("任务事件发布线程池拒绝次数").register(registry);
        queueWaitTimer = Timer.builder("app.task.event.publish.queue.wait")
            .description("任务事件发布排队时间").register(registry);
        Gauge.builder("app.task.event.publish.active", executor, ThreadPoolExecutor::getActiveCount)
            .description("任务事件发布活跃线程数").register(registry);
        Gauge.builder("app.task.event.publish.queue.size", executor, value -> value.getQueue().size())
            .description("任务事件发布等待队列深度").register(registry);
    }

    /** 同一任务只保留一个发布工作；拒绝时保留数据库记录供定时补偿。 */
    public void submit(String taskId, Runnable publish) {
        if (!scheduledTasks.add(taskId)) {
            return;
        }
        long submittedNanos = System.nanoTime();
        try {
            executor.execute(() -> runPublish(taskId, publish, submittedNanos));
        } catch (RejectedExecutionException exception) {
            scheduledTasks.remove(taskId);
            rejectedCounter.increment();
            log.warn("任务事件发布队列已满，等待数据库补偿，taskId={}", taskId);
        }
    }

    /** 1、记录排队耗时；2、执行发布；3、释放任务占位供新事件再次触发。 */
    private void runPublish(String taskId, Runnable publish, long submittedNanos) {
        queueWaitTimer.record(System.nanoTime() - submittedNanos, TimeUnit.NANOSECONDS);
        try {
            publish.run();
        } catch (RuntimeException exception) {
            log.warn("任务事件发布失败，等待数据库补偿，taskId={}", taskId, exception);
        } finally {
            scheduledTasks.remove(taskId);
        }
    }

    /** 为事件发布线程命名，便于定位 Redis 或数据库慢调用。 */
    private ThreadFactory createThreadFactory() {
        AtomicInteger sequence = new AtomicInteger();
        return task -> new Thread(task, "task-event-publish-" + sequence.incrementAndGet());
    }

    /** 停机时等待已提交的发布工作，未完成记录仍由下次启动后的数据库补偿处理。 */
    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(taskProperties.getShutdownTimeout().toMillis(), TimeUnit.MILLISECONDS)) {
                log.warn("任务事件发布线程池停机超时，未执行任务数={}", executor.shutdownNow().size());
            }
        } catch (InterruptedException exception) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
