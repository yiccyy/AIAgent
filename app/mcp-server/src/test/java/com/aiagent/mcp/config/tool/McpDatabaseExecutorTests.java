package com.aiagent.mcp.config.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aiagent.mcp.config.properties.McpDatabaseProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** 验证数据库专用线程池满载时明确拒绝，不在请求线程运行数据库操作。 */
class McpDatabaseExecutorTests {

    @Test
    void shouldRejectWhenWorkerIsBusyAndQueueIsFull() throws Exception {
        // 1、占满唯一工作线程；2、再次提交时确认拒绝；3、释放原操作并关闭线程池。
        McpDatabaseProperties properties = new McpDatabaseProperties();
        properties.setWorkerCount(1);
        properties.setQueueCapacity(0);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (McpDatabaseExecutor executor = new McpDatabaseExecutor(properties, new SimpleMeterRegistry())) {
            CompletableFuture<String> first = CompletableFuture.supplyAsync(() -> executor.executeAndWait(() -> {
                started.countDown();
                await(release);
                return "done";
            }));
            assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();

            assertThatThrownBy(() -> executor.executeAndWait(() -> "second"))
                .isInstanceOf(RejectedExecutionException.class);
            release.countDown();
            assertThat(first.get(2, TimeUnit.SECONDS)).isEqualTo("done");
        }
    }

    private void await(CountDownLatch latch) {
        try {
            if (!latch.await(2, TimeUnit.SECONDS)) {
                throw new IllegalStateException("数据库线程池测试等待超时");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("数据库线程池测试等待被中断", exception);
        }
    }
}
