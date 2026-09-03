package com.aiagent.agent.config.database;

import com.aiagent.agent.config.properties.AppProperties.DatabaseOperationProperties;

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

/**
 * 使用独立、有界且可观测的线程池隔离 MyBatis 阻塞操作。
 */
@Slf4j
public class DatabaseOperationScheduler implements AutoCloseable {

    private static final String THREAD_NAME_PREFIX = "agent-database-operation-";

    private final ThreadPoolExecutor executor;
    private final Scheduler scheduler;
    private final Duration maxQueueWait;
    private final Duration shutdownTimeout;
    private final Timer queueWaitTimer;
    private final Timer executionTimer;
    private final Counter queueExpiredCounter;

    /** 创建数据库阻塞调用的隔离执行环境，防止 MyBatis 占用 WebFlux 线程和无限堆积请求。
     *
     * 创建步骤：1、创建拒绝和耗时指标；2、创建固定大小有界线程池；
     * 3、包装为 Reactor 调度器；4、暴露容量指标。
     */
    public DatabaseOperationScheduler(DatabaseOperationProperties properties, MeterRegistry meterRegistry) {
        this.maxQueueWait = properties.getMaxQueueWait();
        this.shutdownTimeout = properties.getShutdownTimeout();
        this.queueWaitTimer = Timer.builder("agent.database.operation.queue.wait")
            .description("数据库操作进入工作线程前的等待时间").register(meterRegistry);
        this.executionTimer = Timer.builder("agent.database.operation.execution")
            .description("数据库操作实际执行耗时").register(meterRegistry);
        this.queueExpiredCounter = Counter.builder("agent.database.operation.queue.expired")
            .description("超过最大排队时间而放弃执行的数据库操作数量").register(meterRegistry);
        Counter rejectedCounter = Counter.builder("agent.database.operation.rejected")
            .description("数据库操作线程池拒绝的任务数量").register(meterRegistry);
        this.executor = createExecutor(properties, rejectedCounter);
        this.scheduler = Schedulers.fromExecutorService(executor, "database-operation");
        registerCapacityGauges(meterRegistry);
    }

    /** 将同步数据库操作转换为带排队保护和执行耗时记录的 Reactor 链。
     *
     * 提交步骤：1、记录排队起点；2、在线程真正开始工作时校验排队时长；
     * 3、记录实际执行耗时；4、执行同步数据库操作。
     */
    public <T> Mono<T> submit(Callable<T> operation) {
        long submittedNanos = System.nanoTime();
        return Mono.fromCallable(() -> executeOperation(operation, submittedNanos)).subscribeOn(scheduler);
    }

    /**
     * 在线程池中同步执行数据库操作，供已经运行在 Agent 专用线程的普通业务循环使用。
     *
     * <p>这里的同步只发生在 Agent 工作线程，不会阻塞 WebFlux 事件线程；数据库调用仍由数据库专用线程池承载。</p>
     */
    public <T> T submitAndWait(Callable<T> operation) {
        long submittedNanos = System.nanoTime();
        Future<T> future = executor.submit(() -> executeOperation(operation, submittedNanos));
        try {
            return future.get();
        } catch (InterruptedException exception) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待数据库操作完成时被中断", exception);
        } catch (ExecutionException exception) {
            throw propagate(exception.getCause());
        }
    }

    /** 在线程池中执行数据库操作，并拒绝已经超过交互等待预算的任务。 */
    private <T> T executeOperation(Callable<T> operation, long submittedNanos) throws Exception {
        long queueWaitNanos = System.nanoTime() - submittedNanos;
        queueWaitTimer.record(queueWaitNanos, TimeUnit.NANOSECONDS);
        if (queueWaitNanos > maxQueueWait.toNanos()) {
            queueExpiredCounter.increment();
            throw new DatabaseOperationQueueTimeoutException();
        }
        return executionTimer.recordCallable(operation);
    }

    /** 判断异常是否由数据库线程池满载或停止接收任务导致。 */
    public boolean isRejected(Throwable exception) {
        return hasCause(exception, RejectedExecutionException.class);
    }

    /** 判断数据库操作是否在开始执行前已经超过最大排队时长。 */
    public boolean isQueueWaitExpired(Throwable exception) {
        return hasCause(exception, DatabaseOperationQueueTimeoutException.class);
    }

    /** 汇总数据库线程池容量失败，供调用方转换为标准服务不可用错误。 */
    public boolean isCapacityUnavailable(Throwable exception) {
        return isRejected(exception) || isQueueWaitExpired(exception);
    }

    /** 优雅关闭数据库执行资源，避免停机时遗留阻塞线程或未释放调度器。
     *
     * 停机步骤：1、停止接收新任务并等待在途操作；2、超时后中断剩余任务；
     * 3、恢复中断标记；4、释放 Reactor 调度器。
     */
    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(shutdownTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
                int abandonedTaskCount = executor.shutdownNow().size();
                log.warn("数据库操作线程池优雅停机超时，取消剩余任务数={}", abandonedTaskCount);
            }
        } catch (InterruptedException exception) {
            int abandonedTaskCount = executor.shutdownNow().size();
            Thread.currentThread().interrupt();
            log.warn("数据库操作线程池停机等待被中断，取消剩余任务数={}", abandonedTaskCount);
        } finally {
            scheduler.dispose();
        }
    }

    /** 创建有界数据库执行器，用拒绝机制保护连接池和服务实例容量。
     *
     * 创建步骤：1、选择零容量或有界队列；2、固定数据库并发上限；
     * 3、拒绝时记录指标并快速失败。
     */
    private ThreadPoolExecutor createExecutor(DatabaseOperationProperties properties, Counter rejectedCounter) {
        BlockingQueue<Runnable> workQueue = properties.getQueueCapacity() == 0
            ? new SynchronousQueue<>() : new ArrayBlockingQueue<>(properties.getQueueCapacity());
        ThreadPoolExecutor.AbortPolicy abortPolicy = new ThreadPoolExecutor.AbortPolicy();
        return new ThreadPoolExecutor(properties.getWorkerCount(), properties.getWorkerCount(), 0,
            TimeUnit.MILLISECONDS, workQueue, createThreadFactory(), (task, currentExecutor) -> {
                rejectedCounter.increment();
                abortPolicy.rejectedExecution(task, currentExecutor);
            });
    }

    /** 创建可识别来源的数据库线程，并记录逃逸到线程边界的未处理异常。 */
    private ThreadFactory createThreadFactory() {
        AtomicInteger sequence = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, THREAD_NAME_PREFIX + sequence.incrementAndGet());
            thread.setUncaughtExceptionHandler((currentThread, exception) ->
                log.error("数据库操作线程发生未处理异常，thread={}",
                    currentThread.getName(), exception));
            return thread;
        };
    }

    /** 暴露数据库线程池活跃数、队列深度和完成数，支持容量告警与压测调参。 */
    private void registerCapacityGauges(MeterRegistry meterRegistry) {
        Gauge.builder("agent.database.operation.active", executor, ThreadPoolExecutor::getActiveCount)
            .description("当前执行数据库操作的线程数量").register(meterRegistry);
        Gauge.builder("agent.database.operation.queue.size", executor, value -> value.getQueue().size())
            .description("当前等待执行的数据库操作数量").register(meterRegistry);
        Gauge.builder("agent.database.operation.completed", executor, ThreadPoolExecutor::getCompletedTaskCount)
            .description("数据库操作线程池累计完成任务数量").register(meterRegistry);
    }

    /** 沿异常原因链查找容量异常，避免 Reactor 包装后调用方丢失失败语义。 */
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
        return new IllegalStateException("数据库操作执行失败", exception);
    }

    /** 表示任务仍在本地队列中时已经超过最大等待时间，数据库操作尚未执行。 */
    private static final class DatabaseOperationQueueTimeoutException extends RuntimeException {

        private static final long serialVersionUID = 1L;
    }
}
