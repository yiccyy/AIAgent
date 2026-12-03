package com.aiagent.agent.permission;

import com.aiagent.agent.config.properties.PermissionExecutionProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/** 权限查询独占具名有界线程池，不占用 MCP 工具线程或 Reactor 全局线程池。 */
@Component
public class PermissionExecutor implements AutoCloseable {

    private final ThreadPoolExecutor executor;
    private final PermissionExecutionProperties properties;
    private final Timer queueTimer;
    private final Timer executionTimer;
    private final Counter queueExpired;

    /** 1、根据容量输入推导线程和队列；2、配置可感知拒绝；3、注册容量与耗时指标。 */
    public PermissionExecutor(PermissionExecutionProperties properties, MeterRegistry registry) {
        this.properties = properties;
        this.queueTimer = registry.timer("app.permission.queue.wait");
        this.executionTimer = registry.timer("app.permission.execution.duration");
        this.queueExpired = registry.counter("app.permission.queue.expired");
        Counter rejected = registry.counter("app.permission.rejected");
        AtomicInteger sequence = new AtomicInteger();
        this.executor = new ThreadPoolExecutor(properties.workerCount(), properties.workerCount(), 0,
            TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(properties.queueCapacity()),
            task -> new Thread(task, "agent-permission-" + sequence.incrementAndGet()), (task, pool) -> {
                rejected.increment();
                throw new java.util.concurrent.RejectedExecutionException("权限执行资源繁忙");
            });
        Gauge.builder("app.permission.active", executor, ThreadPoolExecutor::getActiveCount).register(registry);
        Gauge.builder("app.permission.queue.size", executor, pool -> pool.getQueue().size()).register(registry);
    }

    /** 1、提交独立权限操作；2、有界等待；3、超时或取消时中断该操作，不影响其他检查。 */
    public <T> T execute(Callable<T> operation) {
        long submitted = System.nanoTime();
        Future<T> future = executor.submit(() -> run(operation, submitted));
        try {
            long budget = properties.getMaxQueueWait().plus(properties.getOperationTimeout()).toMillis();
            return future.get(budget, TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new PermissionUnavailableException("权限检查已取消", exception);
        } catch (TimeoutException exception) {
            future.cancel(true);
            throw new PermissionUnavailableException("权限检查超时", exception);
        } catch (ExecutionException exception) {
            throw new PermissionUnavailableException("权限检查无法完成", exception.getCause());
        }
    }

    /** 工作线程开始前校验排队时长，避免已经过期的权限查询继续访问下游。 */
    private <T> T run(Callable<T> operation, long submitted) throws Exception {
        long waiting = System.nanoTime() - submitted;
        queueTimer.record(waiting, TimeUnit.NANOSECONDS);
        if (waiting > properties.getMaxQueueWait().toNanos()) {
            queueExpired.increment();
            throw new PermissionUnavailableException("权限检查排队超时");
        }
        long started = System.nanoTime();
        try {
            return operation.call();
        } finally {
            executionTimer.record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        }
    }

    /** 停机先停止接收，再等待有限时间；取消尚未执行的 Future，避免等待者挂起。 */
    @jakarta.annotation.PreDestroy
    @Override
    public void close() {
        executor.shutdown();
        try {
            if (executor.awaitTermination(properties.getShutdownTimeout().toMillis(), TimeUnit.MILLISECONDS)) {
                return;
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
        executor.shutdownNow().forEach(task -> {
            if (task instanceof Future<?> future) {
                future.cancel(true);
            }
        });
    }
}
