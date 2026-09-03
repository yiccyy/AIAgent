package com.aiagent.rag.service.config.executor;

import com.aiagent.rag.service.config.properties.AppProperties.RagRetrievalProperties;
import com.aiagent.rag.service.config.properties.AppProperties;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/**
 * RAG 首轮检索并行执行器。
 *
 * <p>每次检索只有关键词召回和 Query Embedding 两个相互独立的下游请求，
 * 因此使用配置数量的专用线程执行，避免同步化后把两个请求变成串行。</p>
 */
@Component
public class RagSearchExecutor {

    private final ThreadPoolExecutor executor;
    private final Duration shutdownTimeout;

    public RagSearchExecutor(AppProperties.RagRetrievalProperties properties) {
        int workerCount = Math.max(2, properties.getParallelSearchWorkerCount());
        this.shutdownTimeout = properties.getSearchShutdownTimeout();
        this.executor = new ThreadPoolExecutor(workerCount, workerCount, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(workerCount), new SearchThreadFactory(), new ThreadPoolExecutor.AbortPolicy());
    }

    /**
     * 并行执行首轮关键词召回和向量生成，并在两者都完成后返回结果。
     *
     * @param firstTask 第一个独立下游请求
     * @param secondTask 第二个独立下游请求
     * @param <T> 第一个请求的结果类型
     * @param <U> 第二个请求的结果类型
     * @return 两个请求的完整结果
     */
    public <T, U> ParallelResult<T, U> execute(Callable<T> firstTask, Callable<U> secondTask) {
        Future<T> first = null;
        Future<U> second = null;
        try {
            first = executor.submit(firstTask);
            second = executor.submit(secondTask);
            return new ParallelResult<>(first.get(), second.get());
        } catch (InterruptedException exception) {
            cancel(first, second);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待 RAG 首轮检索完成时被中断", exception);
        } catch (ExecutionException exception) {
            cancel(first, second);
            throw propagate(exception.getCause());
        } catch (RejectedExecutionException exception) {
            cancel(first, second);
            throw new IllegalStateException("RAG 首轮检索资源暂时繁忙", exception);
        }
    }

    /**
     * 停机步骤：1、停止接收新请求；2、等待已提交任务结束；3、超时后中断剩余任务。
     */
    @PreDestroy
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(shutdownTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException exception) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private void cancel(Future<?> first, Future<?> second) {
        if (first != null) {
            first.cancel(true);
        }
        if (second != null) {
            second.cancel(true);
        }
    }

    private RuntimeException propagate(Throwable exception) {
        if (exception instanceof RuntimeException runtimeException) {
            return runtimeException;
        }
        return new IllegalStateException("RAG 首轮检索失败", exception);
    }

    /** 两个并行请求的结果，使用普通类保持 Java 17 项目约束。 */
    public static final class ParallelResult<T, U> {

        private final T first;
        private final U second;

        public ParallelResult(T first, U second) {
            this.first = first;
            this.second = second;
        }

        public T first() {
            return first;
        }

        public U second() {
            return second;
        }
    }

    private static final class SearchThreadFactory implements ThreadFactory {

        private final AtomicInteger sequence = new AtomicInteger();

        @Override
        public Thread newThread(Runnable task) {
            return new Thread(task, "rag-search-" + sequence.incrementAndGet());
        }
    }
}
