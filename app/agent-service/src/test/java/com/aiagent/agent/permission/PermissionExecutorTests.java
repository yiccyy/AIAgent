package com.aiagent.agent.permission;

import com.aiagent.agent.config.properties.PermissionExecutionProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 验证权限调用的并发上限、拒绝、排队超时、执行超时和取消传播。 */
class PermissionExecutorTests {

    /** 一个工作线程和一个排队位置，第三个请求必须拒绝，不能由调用方线程执行。 */
    @Test
    void shouldBoundConcurrencyAndRejectOverflow() throws Exception {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (PermissionExecutor executor = new PermissionExecutor(properties(), registry)) {
            var first = CompletableFuture.supplyAsync(() -> executor.execute(() -> {
                started.countDown();
                release.await();
                return Thread.currentThread().getName();
            }));
            assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
            var second = CompletableFuture.supplyAsync(() -> executor.execute(() -> true));
            awaitQueue(registry);
            AtomicBoolean invoked = new AtomicBoolean();
            assertThatThrownBy(() -> executor.execute(() -> invoked.getAndSet(true)))
                .isInstanceOf(java.util.concurrent.RejectedExecutionException.class);
            assertThat(invoked.get()).isFalse();
            assertThat(registry.get("app.permission.active").gauge().value()).isEqualTo(1);
            assertThat(registry.get("app.permission.rejected").counter().count()).isEqualTo(1);
            release.countDown();
            assertThat(first.get(2, TimeUnit.SECONDS)).startsWith("agent-permission-");
            assertThat(second.get(2, TimeUnit.SECONDS)).isTrue();
        } finally {
            release.countDown();
        }
    }

    /** 排队超过预算的请求不能触达公司权限接口。 */
    @Test
    void shouldRejectExpiredQueuedOperation() throws Exception {
        PermissionExecutionProperties properties = properties();
        properties.setMaxQueueWait(Duration.ofMillis(30));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (PermissionExecutor executor = new PermissionExecutor(properties, registry)) {
            var first = CompletableFuture.supplyAsync(() -> executor.execute(() -> {
                started.countDown();
                release.await();
                return true;
            }));
            assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
            AtomicBoolean invoked = new AtomicBoolean();
            var second = CompletableFuture.supplyAsync(() -> executor.execute(() -> invoked.getAndSet(true)));
            awaitQueue(registry);
            Thread.sleep(60);
            release.countDown();
            assertThat(first.get(2, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> second.get(2, TimeUnit.SECONDS))
                .hasCauseInstanceOf(PermissionUnavailableException.class);
            assertThat(invoked.get()).isFalse();
            assertThat(registry.get("app.permission.queue.expired").counter().count()).isEqualTo(1);
        } finally {
            release.countDown();
        }
    }

    /** 执行总预算超时后中断查询，后续正常调用仍可使用线程池。 */
    @Test
    void shouldInterruptTimedOutOperationAndRecover() throws Exception {
        PermissionExecutionProperties properties = properties();
        properties.setOperationTimeout(Duration.ofMillis(20));
        properties.setMaxQueueWait(Duration.ofMillis(20));
        CountDownLatch interrupted = new CountDownLatch(1);
        try (PermissionExecutor executor = new PermissionExecutor(properties, new SimpleMeterRegistry())) {
            assertThatThrownBy(() -> executor.execute(() -> {
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException exception) {
                    interrupted.countDown();
                    throw exception;
                }
                return true;
            })).isInstanceOf(PermissionUnavailableException.class);
            assertThat(interrupted.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(executor.execute(() -> true)).isTrue();
        }
    }

    /** 调用方取消时，必须同时中断工作线程并保留调用方中断标记。 */
    @Test
    void shouldPropagateCancellation() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        AtomicBoolean callerInterrupted = new AtomicBoolean();
        try (PermissionExecutor executor = new PermissionExecutor(properties(), new SimpleMeterRegistry())) {
            Thread caller = new Thread(() -> {
                try {
                    executor.execute(() -> {
                        started.countDown();
                        try {
                            Thread.sleep(5000);
                        } catch (InterruptedException exception) {
                            interrupted.countDown();
                            throw exception;
                        }
                        return true;
                    });
                } catch (PermissionUnavailableException exception) {
                    callerInterrupted.set(Thread.currentThread().isInterrupted());
                }
            });
            caller.start();
            assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
            caller.interrupt();
            caller.join(2000);
            assertThat(interrupted.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(callerInterrupted.get()).isTrue();
        }
    }

    /** 使用明确的一线程一队列容量，保证拒绝条件可以稳定复现。 */
    private PermissionExecutionProperties properties() {
        PermissionExecutionProperties properties = new PermissionExecutionProperties();
        properties.setPeakRequestsPerSecond(1);
        properties.setP95Duration(Duration.ofMillis(1));
        properties.setDownstreamConcurrency(1);
        properties.setInstanceCount(1);
        properties.setConnectionLimit(1);
        properties.setMaxQueueWait(Duration.ofSeconds(1));
        properties.setOperationTimeout(Duration.ofSeconds(2));
        properties.setShutdownTimeout(Duration.ofMillis(100));
        return properties;
    }

    /** 等到第二个任务进入队列再发起断言，避免依赖线程调度顺序。 */
    private void awaitQueue(SimpleMeterRegistry registry) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (registry.get("app.permission.queue.size").gauge().value() == 0 && System.nanoTime() < deadline) {
            Thread.sleep(2);
        }
        assertThat(registry.get("app.permission.queue.size").gauge().value()).isEqualTo(1);
    }
}
