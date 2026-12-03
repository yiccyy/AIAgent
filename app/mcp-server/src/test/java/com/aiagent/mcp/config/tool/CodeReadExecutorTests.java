package com.aiagent.mcp.config.tool;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aiagent.mcp.config.properties.AppProperties.CodeReadProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** 验证代码读取专用线程池的超时和容量拒绝不会退化成无界等待。 */
class CodeReadExecutorTests {

    @Test
    void shouldCancelOperationAfterConfiguredTimeout() {
        CodeReadProperties properties = properties();
        properties.setOperationTimeout(Duration.ofMillis(50));
        try (CodeReadExecutor executor = new CodeReadExecutor(properties, new SimpleMeterRegistry())) {
            assertThatThrownBy(() -> executor.executeAndWait(() -> waitAndReturn(500)))
                .isInstanceOf(CodeReadTimeoutException.class);
        }
    }

    @Test
    void shouldRejectWhenWorkerHasNoQueueCapacity() throws Exception {
        CodeReadProperties properties = properties();
        properties.setQueueCapacity(0);
        properties.setOperationTimeout(Duration.ofSeconds(2));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (CodeReadExecutor executor = new CodeReadExecutor(properties, new SimpleMeterRegistry())) {
            CompletableFuture<String> running = CompletableFuture.supplyAsync(() ->
                executor.executeAndWait(() -> awaitRelease(started, release)));
            started.await(1, TimeUnit.SECONDS);

            assertThatThrownBy(() -> executor.executeAndWait(() -> "second"))
                .isInstanceOf(RejectedExecutionException.class);

            release.countDown();
            running.get(1, TimeUnit.SECONDS);
        }
    }

    private CodeReadProperties properties() {
        CodeReadProperties properties = new CodeReadProperties();
        properties.setWorkerCount(1);
        properties.setMaxQueueWait(Duration.ofMillis(200));
        return properties;
    }

    private String waitAndReturn(long milliseconds) {
        try {
            Thread.sleep(milliseconds);
            return "completed";
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return "cancelled";
        }
    }

    private String awaitRelease(CountDownLatch started, CountDownLatch release) {
        started.countDown();
        try {
            release.await(1, TimeUnit.SECONDS);
            return "released";
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return "interrupted";
        }
    }
}
