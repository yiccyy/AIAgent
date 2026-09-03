package com.aiagent.agent.config.tool;

import com.aiagent.agent.config.properties.AppProperties.ToolExecutionProperties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * 验证工具专用调度器的线程隔离、拒绝和最大排队时间。
 */
class ToolExecutionSchedulerTests {

    private ToolExecutionScheduler scheduler;

    @AfterEach
    void tearDown() {
        if (scheduler != null) {
            scheduler.close();
        }
    }

    @Test
    void shouldExecuteOnDedicatedNamedThread() throws Exception {
        // 1、创建单线程工具调度器；2、提交任务；
        // 3、验证没有占用测试线程或公共线程。
        scheduler = createScheduler(1, 1, Duration.ofSeconds(1));

        Future<String> task = scheduler.submitTask("log", () -> Thread.currentThread().getName());

        assertThat(task.get(1, TimeUnit.SECONDS)).startsWith("agent-tool-execution-");
    }

    @Test
    void shouldRejectImmediatelyWhenWorkerAndQueueAreFull() throws InterruptedException {
        // 1、占满唯一工作线程；2、使用零容量队列提交第二个任务；
        // 3、验证 AbortPolicy 显式拒绝。
        scheduler = createScheduler(1, 0, Duration.ofSeconds(1));
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch firstCompleted = new CountDownLatch(1);
        Future<String> firstTask = scheduler.submitTask("log", () -> {
            try {
                return awaitRelease(running, release);
            } finally {
                firstCompleted.countDown();
            }
        });
        assertThat(running.await(1, TimeUnit.SECONDS)).isTrue();

        try {
            assertThatThrownBy(() -> scheduler.submitTask("log", () -> "不应执行"))
                .isInstanceOf(java.util.concurrent.RejectedExecutionException.class);
        } finally {
            release.countDown();
            firstTask.cancel(true);
        }
        assertThat(firstCompleted.await(1, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void shouldDiscardQueuedTaskAfterMaximumQueueWait() throws InterruptedException {
        // 1、占满工作线程并排队第二个任务；2、超过最大排队时间后释放线程；
        // 3、验证工具没有执行。
        scheduler = createScheduler(1, 1, Duration.ofMillis(30));
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean queuedTaskExecuted = new AtomicBoolean();
        scheduler.submitTask("log", () -> awaitRelease(running, release));
        assertThat(running.await(1, TimeUnit.SECONDS)).isTrue();
        Future<String> queuedTask = scheduler.submitTask("log", () -> {
            queuedTaskExecuted.set(true);
            return "不应执行";
        });

        TimeUnit.MILLISECONDS.sleep(80);
        release.countDown();

        assertThatThrownBy(() -> queuedTask.get(1, TimeUnit.SECONDS))
            .satisfies(exception -> assertThat(scheduler.isQueueWaitExpired(exception)).isTrue());
        assertThat(queuedTaskExecuted).isFalse();
    }

    /** 1、设置最小测试线程池；2、创建独立指标注册表；3、返回待关闭调度器。 */
    private ToolExecutionScheduler createScheduler(int workerCount, int queueCapacity,
        Duration maxQueueWait) {
        ToolExecutionProperties properties = new ToolExecutionProperties();
        properties.setWorkerCount(workerCount);
        properties.setQueueCapacity(queueCapacity);
        properties.setMaxConcurrencyPerTask(1);
        properties.setMaxQueueWait(maxQueueWait);
        properties.setShutdownTimeout(Duration.ofSeconds(1));
        return new ToolExecutionScheduler(properties, new SimpleMeterRegistry());
    }

    /** 1、通知测试线程任务已经运行；2、等待测试释放；3、返回固定结果。 */
    private String awaitRelease(CountDownLatch running, CountDownLatch release) throws InterruptedException {
        running.countDown();
        if (!release.await(2, TimeUnit.SECONDS)) {
            throw new AssertionError("测试没有及时释放工具线程");
        }
        return "完成";
    }
}
