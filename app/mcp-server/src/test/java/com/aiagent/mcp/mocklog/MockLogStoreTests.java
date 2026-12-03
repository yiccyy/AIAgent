package com.aiagent.mcp.mocklog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aiagent.mcp.client.DevopsMockDataService;
import com.aiagent.mcp.config.properties.MockLogProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

/** 验证高密度日志接入的索引分页、查询安全、时间映射和完整 Trace 边界。 */
class MockLogStoreTests {

    @TempDir
    Path directory;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Instant anchor = Instant.parse("2026-01-01T00:00:00Z");
    private final Clock clock = Clock.fixed(anchor.plusSeconds(86400), ZoneOffset.UTC);
    private MockLogProperties properties;

    /** 创建独立的小型索引库，包含同 Trace 多行和跨 Trace 分页数据。 */
    @BeforeEach
    void prepareDatabase() throws Exception {
        Path database = directory.resolve("logs");
        try (var connection = DriverManager.getConnection("jdbc:h2:file:" + database, "sa", "");
            var statement = connection.createStatement();
            var schema = getClass().getResourceAsStream("/mock/log-database-schema.sql")) {
            for (String sql : new String(schema.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                if (!sql.isBlank()) {
                    statement.execute(sql);
                }
            }
            statement.execute("INSERT INTO dataset_metadata VALUES ('dataset_end_epoch', '"
                + anchor.getEpochSecond() + "')");
            statement.execute("CREATE INDEX mock_logs_trace ON mock_logs(trace_id, occurred_at)");
            try (var insert = connection.prepareStatement("INSERT INTO mock_logs"
                + " (occurred_at, app_id, environment, trace_id, log_level, log_message, payload)"
                + " VALUES (?, 'test-service', 'uat', ?, ?, ?, ?)")) {
                for (int index = 0; index < 3; index++) {
                    String trace = index < 2 ? "trace-a" : "trace-b";
                    String level = index == 1 ? "ERROR" : "INFO";
                    String message = index == 1 ? "assembler FAILED" : "normal";
                    insert.setLong(1, anchor.minusSeconds(180 - index).getEpochSecond());
                    insert.setString(2, trace);
                    insert.setString(3, level);
                    insert.setString(4, message);
                    insert.setString(5, mapper.writeValueAsString(mapper.createObjectNode()
                        .put("traceId", trace).put("appid", "test-service").put("host.deploy_env", "uat")
                        .put("log.level", level).put("log.msg", message)));
                    insert.executeUpdate();
                }
            }
        }
        properties = new MockLogProperties();
        properties.setEnabled(true);
        properties.setDatabasePath(database.toString());
    }

    @Test
    void shouldPageInDatabaseAndNormalizeTimeAndTraceField() {
        try (var store = new MockLogStore(properties, mapper, clock, new SimpleMeterRegistry())) {
            var first = store.queryLogs("", "test-service", "now-15m", "now", "uat", 1, 2).path("data");
            var second = store.queryLogs("", "test-service", "now-15m", "now", "uat", 2, 2).path("data");
            assertThat(first.path("total").asLong()).isEqualTo(3);
            assertThat(first.path("logs").size()).isEqualTo(2);
            assertThat(second.path("logs").size()).isEqualTo(1);
            assertThat(first.path("logs").get(0).has("traceId")).isFalse();
            assertThat(first.path("logs").get(0).path("timestamp").asText()).startsWith("2026-01-01 23:57:");
        }
    }

    @Test
    void shouldFilterEqualityAndCaseInsensitiveRegexAndDeduplicateTraces() {
        try (var store = new MockLogStore(properties, mapper, clock, new SimpleMeterRegistry())) {
            var error = store.queryLogs("log.level = 'ERROR' and log.msg ~ 'failed'", "test-service",
                "now-15m", "now", "uat", 1, 20).path("data");
            assertThat(error.path("total").asLong()).isEqualTo(1);
            var traces = store.queryTraceIds("", "test-service", "now-15m", "now", "uat", 1, 20).path("data");
            assertThat(traces.path("total").asLong()).isEqualTo(2);
            assertThat(traces.path("logs").size()).isEqualTo(2);
            assertThat(store.traceLogs("trace-a")).hasSize(2);
        }
    }

    @Test
    void shouldRejectUnsafeQueryAndInvalidPageWithoutReturningWholeDataset() {
        try (var store = new MockLogStore(properties, mapper, clock, new SimpleMeterRegistry())) {
            assertThatThrownBy(() -> store.queryLogs("unknown = 'x'", "", "now-1h", "now", "", 1, 20))
                .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> store.queryLogs("", "", "now-1h", "now", "", 1, Integer.MAX_VALUE))
                .isInstanceOf(IllegalArgumentException.class);
            assertThat(store.queryLogs("log.msg = '\" OR 1=1 --'", "", "now-1h", "now", "", 1, 20)
                .path("data").path("total").asLong()).isZero();
        }
    }

    @Test
    void shouldKeepDatabaseReadOnlyAndRejectOversizedTrace() throws Exception {
        byte[] before = Files.readAllBytes(Path.of(properties.getDatabasePath() + ".mv.db"));
        properties.setMaxTraceLogs(1);
        try (var store = new MockLogStore(properties, mapper, clock, new SimpleMeterRegistry())) {
            assertThatThrownBy(() -> store.traceLogs("trace-a")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("返回上限");
        }
        assertThat(Files.readAllBytes(Path.of(properties.getDatabasePath() + ".mv.db"))).isEqualTo(before);
    }

    @Test
    void shouldRouteAllMockLogAndTraceEntryPointsToIndexedStore() {
        try (var store = new MockLogStore(properties, mapper, clock, new SimpleMeterRegistry())) {
            var service = new DevopsMockDataService(mapper, clock);
            service.setMockLogStore(store);
            assertThat(service.queryLogs("", "test-service", "now-15m", "now", "uat", 1, 20)
                .path("data").path("total").asLong()).isEqualTo(3);
            assertThat(service.queryTraceIds("", "test-service", "now-15m", "now", "uat", 1, 20)
                .path("data").path("total").asLong()).isEqualTo(2);
            assertThat(service.queryTraceApps("trace-a").path("data").path("appData").has("test-service")).isTrue();
            assertThat(service.queryTraceLogs("trace-a", List.of("test-service"), "log.level = 'ERROR'")
                .path("data").path("logs").size()).isEqualTo(1);
        }
    }

    @Test
    void shouldSupportFixedSnapshotTimeAndFailOnMissingFile() {
        properties.setMovingTimeEnabled(false);
        try (var store = new MockLogStore(properties, mapper, clock, new SimpleMeterRegistry())) {
            assertThat(store.queryLogs("", "", "2025-12-31 23:55:00", "2026-01-01 00:00:00", "", 1, 20)
                .path("data").path("total").asLong()).isEqualTo(3);
            assertThat(store.queryLogs("", "", "now-15m", "now", "", 1, 20)
                .path("data").path("total").asLong()).isZero();
        }
        properties.setDatabasePath(directory.resolve("missing").toString());
        assertThatThrownBy(() -> new MockLogStore(properties, mapper, clock, new SimpleMeterRegistry()))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("不存在");
    }
}
