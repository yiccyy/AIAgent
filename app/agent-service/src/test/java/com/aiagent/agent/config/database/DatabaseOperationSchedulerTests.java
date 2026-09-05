package com.aiagent.agent.config.database;

import com.aiagent.agent.config.properties.AppProperties.DatabaseOperationProperties;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import reactor.test.StepVerifier;

/**
 * 验证数据库专用调度器的线程隔离、有界拒绝和最大排队时间。
 */
class DatabaseOperationSchedulerTests {

    private DatabaseOperationScheduler scheduler;

    @AfterEach
    void tearDown() {
        if (scheduler != null) {
            scheduler.close();
        }
    }

    @Test
    void shouldExecuteOnDedicatedNamedThread() {
        // 1、创建单线程数据库调度器；2、提交数据库操作；
        // 3、验证没有占用 Reactor 公共线程。
        scheduler = createScheduler(1, 1, Duration.ofSeconds(1));

        StepVerifier.create(scheduler.submitReactive(() -> Thread.currentThread().getName()))
            .assertNext(threadName -> assertThat(threadName).startsWith("agent-database-operation-"))
            .verifyComplete();
    }

    @Test
    void shouldRejectWhenWorkerAndQueueAreFull() throws InterruptedException {
        // 1、占满唯一工作线程；2、使用零容量队列提交第二个操作；3、验证显式拒绝。
        scheduler = createScheduler(1, 0, Duration.ofSeconds(1));
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch firstCompleted = new CountDownLatch(1);
        scheduler.submitReactive(() -> awaitRelease(running, release)).doFinally(signal -> firstCompleted.countDown())
            .subscribe();
        assertThat(running.await(1, TimeUnit.SECONDS)).isTrue();

        try {
            StepVerifier.create(scheduler.submitReactive(() -> "不应执行"))
                .expectErrorMatches(scheduler::isRejected).verify();
        } finally {
            release.countDown();
        }
        assertThat(firstCompleted.await(1, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void shouldDiscardQueuedOperationAfterMaximumQueueWait() throws InterruptedException {
        // 1、占满工作线程并排队第二个操作；2、超过最大排队时间后释放线程；
        // 3、验证操作未执行。
        scheduler = createScheduler(1, 1, Duration.ofSeconds(1));
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean queuedOperationExecuted = new AtomicBoolean();
        AtomicReference<Throwable> queuedFailure = new AtomicReference<>();
        CountDownLatch queuedCompleted = new CountDownLatch(1);
        scheduler.submitReactive(() -> awaitRelease(running, release)).subscribe();
        assertThat(running.await(1, TimeUnit.SECONDS)).isTrue();
        scheduler.submitReactive(() -> {
            queuedOperationExecuted.set(true);
            return "不应执行";
        }).subscribe(ignored -> queuedCompleted.countDown(), exception -> {
            queuedFailure.set(exception);
            queuedCompleted.countDown();
        });

        TimeUnit.MILLISECONDS.sleep(1100);
        release.countDown();

        assertThat(queuedCompleted.await(1, TimeUnit.SECONDS)).isTrue();
        assertThat(queuedOperationExecuted).isFalse();
        assertThat(scheduler.isQueueWaitExpired(queuedFailure.get())).isTrue();
    }

    /** 1、设置最小线程池配置；2、创建独立指标注册表；3、返回待关闭数据库调度器。 */
    private DatabaseOperationScheduler createScheduler(int workerCount, int queueCapacity,
        Duration maxQueueWait) {
        DatabaseOperationProperties properties = new DatabaseOperationProperties();
        properties.setWorkerCount(workerCount);
        properties.setQueueCapacity(queueCapacity);
        properties.setMaxQueueWait(maxQueueWait);
        properties.setShutdownTimeout(Duration.ofSeconds(1));
        return new DatabaseOperationScheduler(properties, new SimpleMeterRegistry());
    }

    /** 1、通知测试线程操作已经运行；2、等待测试释放；3、返回固定结果。 */
    private String awaitRelease(CountDownLatch running, CountDownLatch release) throws InterruptedException {
        running.countDown();
        if (!release.await(2, TimeUnit.SECONDS)) {
            throw new AssertionError("测试没有及时释放数据库线程");
        }
        return "完成";
    }
}
