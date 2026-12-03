package com.aiagent.agent.observability.management;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 管理查询使用独立有界资源，避免刷新面板耗尽任务执行线程。 */
@Component
@ConditionalOnProperty(name = "app.observability.enabled", havingValue = "true")
public class ObservationQueryExecutor {
    private final ThreadPoolExecutor executor;
    private final ThreadPoolExecutor writer;
    private final ObservationProperties properties;
    private final MeterRegistry registry;

    /** 装配本组件需要的可信配置与数据访问依赖。 */
    public ObservationQueryExecutor(ObservationProperties properties, MeterRegistry registry) {
        this.properties = properties;
        this.registry = registry;
        int workers = properties.getQueryWorkers();
        if (workers < 1 || properties.getQueryQueueCapacity() < 1) {
            throw new IllegalArgumentException("观测查询线程数和队列必须为正数");
        }
        executor = new ThreadPoolExecutor(workers, workers, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(properties.getQueryQueueCapacity()), runnable -> {
                Thread thread = new Thread(runnable, "observation-query");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
        Gauge.builder("app.observation.query.active", executor, ThreadPoolExecutor::getActiveCount).register(registry);
        Gauge.builder("app.observation.query.queue", executor, pool -> pool.getQueue().size()).register(registry);
        writer = pool(properties.getWriteWorkers(), properties.getWriteQueueCapacity(), "observation-write");
        Gauge.builder("app.observation.write.active", writer, ThreadPoolExecutor::getActiveCount).register(registry);
        Gauge.builder("app.observation.write.queue", writer, pool -> pool.getQueue().size()).register(registry);
    }

    /** 1、限额提交；2、有界等待；3、超时取消；4、把资源异常转换为可识别状态。 */
    public <T> T execute(Callable<T> operation) {
        Future<T> future;
        try {
            long submitted = System.nanoTime();
            future = executor.submit(() -> {
                long waited = System.nanoTime() - submitted;
                registry.timer("app.observation.query.queue.wait").record(waited, TimeUnit.NANOSECONDS);
                if (waited > properties.getQueryMaxQueueWait().toNanos()) {
                    registry.counter("app.observation.query.expired").increment();
                    throw new ObservationException(429, "OBS_TOO_MANY_REQUESTS", "查询排队超时，请稍后重试");
                }
                return operation.call();
            });
        } catch (java.util.concurrent.RejectedExecutionException exception) {
            registry.counter("app.observation.query.rejected").increment();
            throw new ObservationException(429, "OBS_TOO_MANY_REQUESTS", "查询繁忙，请稍后重试");
        }
        try {
            return future.get(properties.getQueryTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException exception) {
            future.cancel(true);
            throw new ObservationException(504, "OBS_QUERY_TIMEOUT", "查询超时，请缩小范围");
        } catch (InterruptedException exception) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new ObservationException(503, "OBS_SOURCE_UNAVAILABLE", "查询已中断");
        } catch (ExecutionException exception) {
            if (exception.getCause() instanceof ObservationException expected) {
                throw expected;
            }
            throw new ObservationException(503, "OBS_SOURCE_UNAVAILABLE", "数据源暂时不可用");
        }
    }

    /** 独立写入预算避免面板刷新挤掉采集，排队过期与拒绝都计入缺口。 */
    public void observe(Runnable operation) {
        long submitted = System.nanoTime();
        try {
            writer.execute(() -> {
                long waited = System.nanoTime() - submitted;
                registry.timer("app.observation.write.queue.wait").record(waited, TimeUnit.NANOSECONDS);
                if (waited > properties.getWriteMaxQueueWait().toNanos()) {
                    registry.counter("app.observation.write.failed").increment();
                    return;
                }
                try {
                    operation.run();
                } catch (RuntimeException exception) {
                    registry.counter("app.observation.write.failed").increment();
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException exception) {
            registry.counter("app.observation.write.failed").increment();
        }
    }

    /** 停止接收新查询，并取消剩余查询，业务执行池不受影响。 */
    @PreDestroy
    public void close() {
        executor.shutdownNow();
        writer.shutdown();
        try {
            if (!writer.awaitTermination(properties.getQueryTimeout().toMillis(), TimeUnit.MILLISECONDS)) {
                registry.counter("app.observation.write.failed").increment(writer.shutdownNow().size());
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            writer.shutdownNow();
        }
    }

    /** 专用线程池统一验证有界容量，禁止调用方执行阻塞写入。 */
    private ThreadPoolExecutor pool(int workers, int capacity, String name) {
        if (workers < 1 || capacity < 1) {
            throw new IllegalArgumentException("观测写入线程数与队列容量必须为正数");
        }
        return new ThreadPoolExecutor(workers, workers, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(capacity), runnable -> {
                Thread thread = new Thread(runnable, name);
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    }
}
