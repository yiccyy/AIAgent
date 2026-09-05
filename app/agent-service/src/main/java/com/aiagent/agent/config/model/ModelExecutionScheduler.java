package com.aiagent.agent.config.model;

import com.aiagent.agent.config.properties.AppProperties.ModelExecutionProperties;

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
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/** 使用独立、有界且可观测的线程池隔离摘要模型调用。 */
@Slf4j
public class ModelExecutionScheduler implements AutoCloseable {

    private static final String THREAD_NAME_PREFIX = "agent-model-execution-";

    private final ThreadPoolExecutor executor;
    private final Scheduler scheduler;
    private final Duration maxQueueWait;
    private final Duration shutdownTimeout;
    private final Timer queueWaitTimer;
    private final Timer executionTimer;
    private final Counter queueExpiredCounter;

    /** 创建摘要模型的隔离执行环境，避免模型调用与数据库、工具共享容量。
     *
     * 创建步骤：1、创建固定有界线程池；2、注册排队和执行指标；
     * 3、包装为 Reactor 调度器。
     *
     * <p>为什么单独建池：模型调用可能长时间占用线程，
     * 不能与数据库和工具共享容量。</p>
     */
    public ModelExecutionScheduler(ModelExecutionProperties properties, MeterRegistry meterRegistry) {
        this.maxQueueWait = properties.getMaxQueueWait();
        this.shutdownTimeout = properties.getShutdownTimeout();
        this.queueWaitTimer = Timer.builder("agent.model.execution.queue.wait")
            .description("摘要模型任务进入工作线程前的等待时间").register(meterRegistry);
        this.executionTimer = Timer.builder("agent.model.execution.duration")
            .description("摘要模型调用执行耗时").register(meterRegistry);
        this.queueExpiredCounter = Counter.builder("agent.model.execution.queue.expired")
            .description("超过最大排队时间而放弃的摘要模型任务数量").register(meterRegistry);
        Counter rejectedCounter = Counter.builder("agent.model.execution.rejected")
            .description("摘要模型线程池拒绝的任务数量").register(meterRegistry);
        this.executor = createExecutor(properties, rejectedCounter);
        this.scheduler = Schedulers.fromExecutorService(executor, "model-execution");
        registerCapacityGauges(meterRegistry);
}
    /** 将摘要模型调用转换为带排队保护和超时监控的 Reactor 链。
     *
     * 提交步骤：1、记录排队起点；2、检查排队时长；
     * 3、在线程池中执行模型调用。
     */
    public <T> Mono<T> submitReactive(Callable<T> operation) {
        long submittedNanos = System.nanoTime();
        return Mono.fromCallable(() -> execute(operation, submittedNanos)).subscribeOn(scheduler);
    }

    /** 返回模型专用 Reactor 调度器，保证流式模型调用不运行在任务或请求线程。 */
    public Scheduler scheduler() {
        return scheduler;
    }

    /** 在线程池中执行模型调用，供 Agent 主循环使用。 */
    public <T> T submitAndWait(Callable<T> operation) {
        long submittedNanos = System.nanoTime();
        Future<T> future = executor.submit(() -> execute(operation, submittedNanos));
        try {
            return future.get();
        } catch (InterruptedException exception) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待模型调用完成时被中断", exception);
        } catch (ExecutionException exception) {
            throw propagate(exception.getCause());
        }
    }

    /** 在线程池中执行并限制等待时长，避免摘要模型异常时长期占用任务线程。 */
    public <T> T submitAndWait(Callable<T> operation, Duration timeout) {
        long submittedNanos = System.nanoTime();
        Future<T> future = executor.submit(() -> execute(operation, submittedNanos));
        try {
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待模型调用完成时被中断", exception);
        } catch (TimeoutException exception) {
            future.cancel(true);
            throw new IllegalStateException("模型调用超时", exception);
        } catch (ExecutionException exception) {
            throw propagate(exception.getCause());
        }
    }

    /** 判断摘要模型调用是否因本地线程池拒绝而未真正发起。 */
    public boolean isRejected(Throwable exception) {
        return hasCause(exception, RejectedExecutionException.class);
    }

    /** 判断摘要模型调用是否在发起前就因排队超时失去交互价值。 */
    public boolean isQueueWaitExpired(Throwable exception) {
        return hasCause(exception, ModelExecutionQueueTimeoutException.class);
    }

    /** 汇总模型线程池容量失败，避免调用方在本地资源不足时无限等待。 */
    public boolean isCapacityUnavailable(Throwable exception) {
        return isRejected(exception) || isQueueWaitExpired(exception);
    }

    /** 关闭摘要模型执行资源，优先等待在途调用，超时后中断并释放调度器。 */
    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(shutdownTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
                int abandonedTaskCount = executor.shutdownNow().size();
                log.warn("模型线程池优雅停机超时，取消剩余任务数={}", abandonedTaskCount);
            }
        } catch (InterruptedException exception) {
            int abandonedTaskCount = executor.shutdownNow().size();
            Thread.currentThread().interrupt();
            log.warn("模型线程池停机等待被中断，取消剩余任务数={}", abandonedTaskCount);
        } finally {
            scheduler.dispose();
        }
    }

    /** 在线程池中执行摘要模型调用，并拒绝超过排队预算的任务。 */
    private <T> T execute(Callable<T> operation, long submittedNanos) throws Exception {
        long queueWaitNanos = System.nanoTime() - submittedNanos;
        queueWaitTimer.record(queueWaitNanos, TimeUnit.NANOSECONDS);
        if (queueWaitNanos > maxQueueWait.toNanos()) {
            queueExpiredCounter.increment();
            throw new ModelExecutionQueueTimeoutException();
        }
        return executionTimer.recordCallable(operation);
    }

    /** 创建有界模型执行器，用快速拒绝保护模型供应商并发配额。 */
    private ThreadPoolExecutor createExecutor(ModelExecutionProperties properties,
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

    /** 创建可识别模型调用来源的线程，并记录未处理异常。 */
    private ThreadFactory createThreadFactory() {
        AtomicInteger sequence = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, THREAD_NAME_PREFIX + sequence.incrementAndGet());
            thread.setUncaughtExceptionHandler((currentThread, exception) ->
                log.error("模型线程发生未处理异常，thread={}", currentThread.getName(), exception));
            return thread;
        };
    }

    /** 暴露模型线程池活跃数和队列深度，支持下游并发容量告警。 */
    private void registerCapacityGauges(MeterRegistry meterRegistry) {
        Gauge.builder("agent.model.execution.active", executor, ThreadPoolExecutor::getActiveCount)
            .description("当前执行摘要模型调用的线程数").register(meterRegistry);
        Gauge.builder("agent.model.execution.queue.size", executor, value -> value.getQueue().size())
            .description("当前等待摘要模型调用的任务数").register(meterRegistry);
        Gauge.builder("agent.model.execution.completed", executor, ThreadPoolExecutor::getCompletedTaskCount)
            .description("摘要模型线程池累计完成任务数").register(meterRegistry);
    }

    /** 沿异常原因链查找模型容量异常，避免 Reactor 包装后丢失失败原因。 */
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
        return new IllegalStateException("模型调用执行失败", exception);
    }

    /** 表示摘要模型任务尚未发起调用就已超过本地排队时限。 */
    private static final class ModelExecutionQueueTimeoutException extends RuntimeException {

        private static final long serialVersionUID = 1L;
    }

}
