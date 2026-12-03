package com.aiagent.agent.config.tool;

import com.aiagent.agent.config.properties.AppProperties.ToolExecutionProperties;
import com.aiagent.agent.observability.HarnessLog;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.Map;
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
import java.util.function.LongConsumer;
import lombok.extern.slf4j.Slf4j;

/**
 * 使用固定工作线程、有界队列和 AbortPolicy 隔离工具调用。
 */
@Slf4j
public class ToolExecutionScheduler implements AutoCloseable {

    private static final String THREAD_NAME_PREFIX = "agent-tool-execution-";

    private final ThreadPoolExecutor executor;
    private final Duration maxQueueWait;
    private final Duration shutdownTimeout;
    private final Timer queueWaitTimer;
    private final Counter queueExpiredCounter;
    private final Map<String, ToolExecutionScheduler> categorySchedulers;
    private final String poolName;

    /** 创建按工具类型隔离的调用资源，避免不同下游查询相互占满线程和队列。 */
    public ToolExecutionScheduler(ToolExecutionProperties properties, MeterRegistry meterRegistry) {
        this.categorySchedulers = Map.of(
            "log", new ToolExecutionScheduler(properties, meterRegistry, "log"),
            "metric", new ToolExecutionScheduler(properties, meterRegistry, "metric"),
            "trace", new ToolExecutionScheduler(properties, meterRegistry, "trace"),
            "sandbox", new ToolExecutionScheduler(properties, meterRegistry, "sandbox"));
        this.poolName = "all";
        this.executor = null;
        this.maxQueueWait = null;
        this.shutdownTimeout = null;
        this.queueWaitTimer = null;
        this.queueExpiredCounter = null;
    }

    /** 创建一个具名工具类型线程池，供外层根据工具类别选择执行资源。 */
    private ToolExecutionScheduler(ToolExecutionProperties properties, MeterRegistry meterRegistry,
        String poolName) {
        this.categorySchedulers = Map.of();
        this.poolName = poolName;
        Counter rejectedCounter = Counter.builder("app.tool.execution." + poolName + ".rejected")
            .description("工具线程池拒绝的任务数量").register(meterRegistry);
        this.maxQueueWait = properties.getMaxQueueWait();
        this.shutdownTimeout = properties.getShutdownTimeout();
        this.queueWaitTimer = Timer.builder("app.tool.execution." + poolName + ".queue.wait")
            .description("工具任务进入工作线程前的等待时间").publishPercentileHistogram().register(meterRegistry);
        this.queueExpiredCounter = Counter.builder("app.tool.execution." + poolName + ".queue.expired")
            .description("超过最大排队时间而放弃执行的工具任务数量").register(meterRegistry);
        this.executor = createExecutor(properties, rejectedCounter);
        registerCapacityGauges(meterRegistry);
    }

    /** 提交一个工具调用并返回 Future，供主循环按批次等待并发工具结果。 */
    public <T> Future<T> submitTask(String toolName, Callable<T> task) {
        return submitTask(toolName, task, ignored -> { });
    }

    /** 排队值只在工作线程取得任务时采集，回调不能延迟或改变工具执行结果。 */
    public <T> Future<T> submitTask(String toolName, Callable<T> task, LongConsumer queueObserver) {
        return selectedScheduler(toolName).submitFuture(task, queueObserver);
    }

    /** 在线程开始执行前检查排队时长，避免失去交互价值的调用继续占用资源。 */
    private <T> Future<T> submitFuture(Callable<T> task, LongConsumer queueObserver) {
        long submittedNanos = System.nanoTime();
        return executor.submit(() -> {
            long queueWaitNanos = System.nanoTime() - submittedNanos;
            queueWaitTimer.record(queueWaitNanos, TimeUnit.NANOSECONDS);
            observeQueue(queueObserver, queueWaitNanos);
            if (queueWaitNanos > maxQueueWait.toNanos()) {
                queueExpiredCounter.increment();
                HarnessLog.event("THREAD_POOL_QUEUE_EXPIRED", null).field("poolName", "tool-" + poolName)
                    .field("queueWaitMs", TimeUnit.NANOSECONDS.toMillis(queueWaitNanos))
                    .field("maxQueueWaitMs", maxQueueWait.toMillis()).warn();
                throw new ToolExecutionQueueTimeoutException();
            }
            return task.call();
        });
    }

    /** 即使观测回调失败也继续既定排队保护，禁止观测代码替代工具终态。 */
    private void observeQueue(LongConsumer observer, long nanos) {
        try {
            observer.accept(nanos);
        } catch (RuntimeException exception) {
            HarnessLog.event("TOOL_QUEUE_OBSERVATION_FAILED", null).field("poolName", poolName)
                .field("exceptionType", exception.getClass().getSimpleName()).warn();
        }
    }

    /** 判断异常是否表示本地线程池拒绝了任务，供上层转换为稳定的资源繁忙结果。 */
    public boolean isRejected(Throwable exception) {
        return hasCause(exception, RejectedExecutionException.class);
    }

    /** 判断任务是否在真正执行前已经超过最大排队时间。 */
    public boolean isQueueWaitExpired(Throwable exception) {
        return hasCause(exception, ToolExecutionQueueTimeoutException.class);
    }

    /** 汇总本地容量不足类型，供调用方将拒绝和排队超时转换为独立工具终态。 */
    public boolean isCapacityUnavailable(Throwable exception) {
        return isRejected(exception) || isQueueWaitExpired(exception);
    }

    /** 关闭工具线程池，优先等待在途调用，超时后中断剩余任务并释放线程池资源。 */
    @Override
    public void close() {
        if (!categorySchedulers.isEmpty()) {
            categorySchedulers.values().forEach(ToolExecutionScheduler::close);
            return;
        }
        executor.shutdown();
        try {
            if (!executor.awaitTermination(shutdownTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
                int abandonedTaskCount = executor.shutdownNow().size();
                log.warn("工具线程池优雅停机超时，取消剩余任务数={}", abandonedTaskCount);
            }
        } catch (InterruptedException exception) {
            int abandonedTaskCount = executor.shutdownNow().size();
            Thread.currentThread().interrupt();
            log.warn("工具线程池停机等待被中断，取消剩余任务数={}", abandonedTaskCount);
        }
    }

    /** 创建固定线程数和有界队列的执行器，用显式拒绝避免工具任务无限堆积。 */
    private ThreadPoolExecutor createExecutor(ToolExecutionProperties properties, Counter rejectedCounter) {
        BlockingQueue<Runnable> workQueue = properties.getQueueCapacity() == 0
            ? new SynchronousQueue<>() : new ArrayBlockingQueue<>(properties.getQueueCapacity());
        ThreadPoolExecutor.AbortPolicy abortPolicy = new ThreadPoolExecutor.AbortPolicy();
        return new ThreadPoolExecutor(properties.getWorkerCount(), properties.getWorkerCount(), 0,
            TimeUnit.MILLISECONDS, workQueue, createThreadFactory(), (task, currentExecutor) -> {
                rejectedCounter.increment();
                HarnessLog.event("THREAD_POOL_REJECTED", null).field("poolName", "tool-" + poolName)
                    .field("activeCount", currentExecutor.getActiveCount())
                    .field("queueSize", currentExecutor.getQueue().size())
                    .field("maxThreads", currentExecutor.getMaximumPoolSize()).warn();
                abortPolicy.rejectedExecution(task, currentExecutor);
            });
    }

    /** 创建可按工具类别识别的线程，并记录逃逸到线程边界的未处理异常。 */
    private ThreadFactory createThreadFactory() {
        AtomicInteger sequence = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, THREAD_NAME_PREFIX + poolName + "-"
                + sequence.incrementAndGet());
            thread.setUncaughtExceptionHandler((currentThread, exception) ->
                log.error("工具执行线程发生未处理异常，thread={}", currentThread.getName(), exception));
            return thread;
        };
    }

    /** 暴露线程池运行状态，支持容量告警、问题定位和压测调参。 */
    private void registerCapacityGauges(MeterRegistry meterRegistry) {
        Gauge.builder("app.tool.execution.active", executor, ThreadPoolExecutor::getActiveCount)
            .tag("pool", poolName).description("当前执行工具任务的线程数量").register(meterRegistry);
        Gauge.builder("app.tool.execution.queue.size", executor, value -> value.getQueue().size())
            .tag("pool", poolName).description("当前等待执行的工具任务数量").register(meterRegistry);
        Gauge.builder("app.tool.execution.completed", executor, ThreadPoolExecutor::getCompletedTaskCount)
            .tag("pool", poolName).description("工具线程池累计完成的任务数量").register(meterRegistry);
    }

    /** 沿异常原因链查找真实容量异常，避免 Reactor 包装后上层误判失败原因。 */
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

    /** 将工具名称映射到资源池，隔离日志、指标和链路查询，未知工具回退到默认池。 */
    private ToolExecutionScheduler selectedScheduler(String toolName) {
        if (categorySchedulers.isEmpty()) {
            return this;
        }
        String normalized = toolName == null ? "" : toolName.toLowerCase();
        if (normalized.contains("metric")) {
            return categorySchedulers.get("metric");
        }
        if (normalized.contains("trace")) {
            return categorySchedulers.get("trace");
        }
        if (normalized.contains("sandbox")) {
            return categorySchedulers.get("sandbox");
        }
        return categorySchedulers.get("log");
    }

    /**
     * 表示任务仍在本地队列中时就已经失去交互价值，工具尚未被调用。
     */
    private static final class ToolExecutionQueueTimeoutException extends RuntimeException {

        private static final long serialVersionUID = 1L;
    }
}
