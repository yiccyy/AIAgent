package com.aiagent.agent.observability.management;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 使用可控屏障验证真实执行器的容量、超时和失败隔离，不依赖时间碰运气。 */
class ObservationQueryExecutorTests {
    private ObservationQueryExecutor executor;
    private SimpleMeterRegistry registry;
    private ObservationProperties properties;

    @BeforeEach
    void createSmallBoundedExecutor() {
        properties = new ObservationProperties();
        properties.setQueryWorkers(1);
        properties.setQueryQueueCapacity(1);
        properties.setQueryTimeout(Duration.ofSeconds(3));
        properties.setWriteWorkers(1);
        properties.setWriteQueueCapacity(1);
        registry = new SimpleMeterRegistry();
        executor = new ObservationQueryExecutor(properties, registry);
    }

    @AfterEach
    void closeTestResources() {
        executor.close();
        registry.close();
    }

    @Test
    void saturatedWorkerAndQueueRejectQueriesWithoutRunningCaller() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var callers = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var first = callers.submit(() -> executor.execute(() -> {
                awaitBarrier(started, release);
                return "首个查询";
            }));
            assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
            var second = callers.submit(() -> executor.execute(() -> "排队查询"));
            await().atMost(2, TimeUnit.SECONDS)
                .until(() -> registry.get("app.observation.query.queue").gauge().value() == 1);
            assertThatThrownBy(() -> executor.execute(() -> "不应运行"))
                .isInstanceOfSatisfying(ObservationException.class,
                    exception -> assertThat(exception.getCode()).isEqualTo("OBS_TOO_MANY_REQUESTS"));
            assertThat(registry.get("app.observation.query.rejected").counter().count()).isEqualTo(1);
            release.countDown();
            assertThat(first.get(2, TimeUnit.SECONDS)).isEqualTo("首个查询");
            assertThat(second.get(2, TimeUnit.SECONDS)).isEqualTo("排队查询");
        } finally {
            release.countDown();
            callers.shutdownNow();
        }
    }

    @Test
    void timeoutInterruptsInFlightQueryAndReturnsLimitedError() throws Exception {
        properties.setQueryTimeout(Duration.ofMillis(150));
        CountDownLatch interrupted = new CountDownLatch(1);
        assertThatThrownBy(() -> executor.execute(() -> {
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException exception) {
                interrupted.countDown();
                Thread.currentThread().interrupt();
            }
            return null;
        })).isInstanceOfSatisfying(ObservationException.class, exception -> {
            assertThat(exception.getStatus()).isEqualTo(504);
            assertThat(exception.getCode()).isEqualTo("OBS_QUERY_TIMEOUT");
        });
        assertThat(interrupted.await(2, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void optionalObservationFailureIsCountedAndDoesNotPoisonNextQuery() {
        executor.observe(() -> {
            throw new IllegalStateException("仅用于故障测试");
        });
        assertThat(executor.execute(() -> "正常查询")).isEqualTo("正常查询");
        await().atMost(2, TimeUnit.SECONDS)
            .until(() -> registry.find("app.observation.write.failed").counter() != null);
        assertThat(registry.get("app.observation.write.failed").counter().count()).isEqualTo(1);
    }

    @Test
    void blockedObservationWriterCannotOccupyQueryWorker() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        executor.observe(() -> awaitBarrier(started, release));
        try {
            assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(executor.execute(() -> "独立查询")).isEqualTo("独立查询");
        } finally {
            release.countDown();
        }
    }

    /** 主线程知道工作任务已进入屏障后，才能稳定地占满队列和触发拒绝。 */
    private void awaitBarrier(CountDownLatch started, CountDownLatch release) {
        started.countDown();
        try {
            release.await();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }
}
