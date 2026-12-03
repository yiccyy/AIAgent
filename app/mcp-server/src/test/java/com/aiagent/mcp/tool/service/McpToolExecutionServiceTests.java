package com.aiagent.mcp.tool.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.aiagent.mcp.tool.repository.McpToolExecutionRepository;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** 验证数据库唯一键、失联接管和重复请求读取原结果的完整链路。 */
@SpringBootTest(properties = {
    "app.sandbox-client.auth-token=test-token",
    "spring.datasource.url=jdbc:h2:mem:mcp_execution_test;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.datasource.driver-class-name=org.h2.Driver",
    "spring.datasource.username=sa",
    "spring.datasource.password=",
    "app.tool-execution.wait-timeout=3s",
    "app.tool-execution.poll-interval=20ms"
})
class McpToolExecutionServiceTests {

    @Autowired
    private McpToolExecutionService executionService;

    @Autowired
    private McpToolExecutionRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** 同键同参数只执行一次，并从持久化记录取回原结果。 */
    @Test
    void shouldReturnStoredResultForDuplicateCall() {
        String key = key();
        AtomicInteger calls = new AtomicInteger();
        McpToolExecutionResult first = executionService.execute(key, "write_data", Map.of("value", 1), () -> {
            calls.incrementAndGet();
            return success();
        });
        McpToolExecutionResult second = executionService.execute(key, "write_data", Map.of("value", 1), () -> {
            calls.incrementAndGet();
            return success();
        });

        assertThat(first.getEnvelope()).isEqualTo(second.getEnvelope());
        assertThat(calls).hasValue(1);
        assertThat(repository.find(key).getStatus()).isEqualTo("SUCCEEDED");
    }

    /** 相同键不能用于另一组参数，防止错误返回其他业务操作的结果。 */
    @Test
    void shouldRejectDifferentArguments() {
        String key = key();
        executionService.execute(key, "write_data", Map.of("value", 1), this::success);

        McpToolExecutionResult result = executionService.execute(key, "write_data",
            Map.of("value", 2), this::success);

        assertThat(result.getEnvelope().get("status")).isEqualTo("REJECTED");
        assertThat(result.isError()).isTrue();
    }

    /** 不确定结果允许同键接管，下游按相同键去重并返回原操作结果。 */
    @Test
    void shouldRetryUnknownResultWithSameKey() {
        String key = key();
        executionService.execute(key, "write_data", Map.of("value", 1), () ->
            new McpToolExecutionResult(Map.of("status", "UNKNOWN", "description", "响应丢失",
                "result", ""), true));

        McpToolExecutionResult result = executionService.execute(key, "write_data",
            Map.of("value", 1), this::success);

        assertThat(result.getEnvelope().get("status")).isEqualTo("SUCCESS");
        assertThat(repository.find(key).getStatus()).isEqualTo("SUCCEEDED");
    }

    /** 恢复后的工具版本拒绝调用时保留未知状态，不能推断旧操作失败。 */
    @Test
    void shouldKeepUnknownWhenRecoveredCallIsRejected() {
        String key = key();
        executionService.execute(key, "write_data", Map.of("value", 1), () ->
            new McpToolExecutionResult(Map.of("status", "UNKNOWN", "description", "响应丢失",
                "result", ""), true));

        McpToolExecutionResult result = executionService.execute(key, "write_data",
            Map.of("value", 1), () -> new McpToolExecutionResult(Map.of("status", "REJECTED",
                "description", "工具定义变化", "result", ""), true));

        assertThat(result.getEnvelope().get("status")).isEqualTo("UNKNOWN");
        assertThat(repository.find(key).getStatus()).isEqualTo("UNKNOWN");
    }

    /** 当前执行仍持有租约时，重复请求等待原执行而不调用下游第二次。 */
    @Test
    void shouldWaitForActiveCall() throws Exception {
        String key = key();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        CompletableFuture<McpToolExecutionResult> first = CompletableFuture.supplyAsync(() ->
            executionService.execute(key, "write_data", Map.of("value", 1), () -> {
                calls.incrementAndGet();
                started.countDown();
                await(release);
                return success();
            }));
        assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<McpToolExecutionResult> second = CompletableFuture.supplyAsync(() ->
            executionService.execute(key, "write_data", Map.of("value", 1), () -> {
                calls.incrementAndGet();
                return success();
            }));
        release.countDown();

        assertThat(first.get(3, TimeUnit.SECONDS).getEnvelope().get("status")).isEqualTo("SUCCESS");
        assertThat(second.get(3, TimeUnit.SECONDS).getEnvelope().get("status")).isEqualTo("SUCCESS");
        assertThat(calls).hasValue(1);
    }

    /** 已过期执行者只能由一个新请求接管。 */
    @Test
    void shouldClaimExpiredExecution() {
        String key = key();
        executionService.execute(key, "write_data", Map.of("value", 1), () ->
            new McpToolExecutionResult(Map.of("status", "UNKNOWN", "description", "未收到响应",
                "result", ""), true));
        Instant expired = Instant.now().minusSeconds(1);
        jdbcTemplate.update("UPDATE mcp_tool_execution SET status = 'RUNNING', lease_until = ? "
            + "WHERE idempotency_key = ?", java.sql.Timestamp.from(expired), key);

        McpToolExecutionResult result = executionService.execute(key, "write_data",
            Map.of("value", 1), this::success);

        assertThat(result.getEnvelope().get("status")).isEqualTo("SUCCESS");
        assertThat(repository.find(key).getStatus()).isEqualTo("SUCCEEDED");
    }

    /** 租约接管后，原执行者即使迟到也不能覆盖新执行者的结果。 */
    @Test
    void shouldRejectLateResultFromOldOwner() {
        String key = key();
        Instant now = Instant.now();
        assertThat(repository.create(key, "write_data", "b".repeat(64), "old-owner",
            now.minusSeconds(2), now.minusSeconds(1))).isTrue();
        assertThat(repository.claim(key, "old-owner", "new-owner", now,
            now.plusSeconds(30))).isTrue();

        assertThat(repository.complete(key, "old-owner", "SUCCEEDED", "{}", false, now)).isFalse();
        assertThat(repository.complete(key, "new-owner", "SUCCEEDED", "{}", false, now)).isTrue();
    }

    private McpToolExecutionResult success() {
        return new McpToolExecutionResult(Map.of("status", "SUCCESS", "description", "执行成功",
            "result", Map.of("value", 1)), false);
    }

    private String key() {
        return UUID.randomUUID().toString().replace("-", "")
            + UUID.randomUUID().toString().replace("-", "");
    }

    private void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(2, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待并发测试时被中断", exception);
        }
    }
}
