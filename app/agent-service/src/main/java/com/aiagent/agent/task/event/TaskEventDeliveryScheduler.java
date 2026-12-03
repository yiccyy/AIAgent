package com.aiagent.agent.task.event;

import com.aiagent.agent.config.properties.AppProperties.AgentTaskProperties;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/** 独立承载 SSE 响应写入，避免慢客户端占用 Redis 网络线程或数据库回调线程。 */
@Component
public class TaskEventDeliveryScheduler implements AutoCloseable {

    private final ThreadPoolExecutor executor;
    private final Scheduler scheduler;

    /** 线程数和排队容量受本实例任务容量约束，不创建无界发送工作。 */
    public TaskEventDeliveryScheduler(AgentTaskProperties properties, MeterRegistry registry) {
        int workers = properties.getWorkerCount();
        int queueCapacity = Math.max(1, workers + properties.getQueueCapacity());
        executor = new ThreadPoolExecutor(workers, workers, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(queueCapacity), createThreadFactory(), new ThreadPoolExecutor.AbortPolicy());
        scheduler = Schedulers.fromExecutorService(executor);
        Gauge.builder("app.task.event.delivery.active", executor, ThreadPoolExecutor::getActiveCount)
            .description("SSE 事件发送活跃线程数").register(registry);
        Gauge.builder("app.task.event.delivery.queue.size", executor, value -> value.getQueue().size())
            .description("SSE 事件发送等待队列深度").register(registry);
    }

    /** 提供独立 Reactor 调度器，调用方仅在实际写入响应前切换线程。 */
    public Scheduler scheduler() {
        return scheduler;
    }

    /** 给发送线程命名，便于排查慢客户端。 */
    private ThreadFactory createThreadFactory() {
        AtomicInteger sequence = new AtomicInteger();
        return task -> new Thread(task, "task-event-delivery-" + sequence.incrementAndGet());
    }

    /** 服务停止时释放专用发送线程。 */
    @Override
    public void close() {
        scheduler.dispose();
    }
}
