package com.aiagent.mcp.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.aiagent.mcp.tool.request.QueryLogToolRequest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.JsonNode;

/**
 * 验证 Python MockData 的主要查询能力在 Java MCP 服务中可以独立运行。
 */
class DevopsMockDataServiceTests {

    private final DevopsMockDataService service = new DevopsMockDataService(new ObjectMapper());

    @Test
    void shouldQueryLogsAndTraceDataFromMockDataset() {
        // 1、按错误级别查询已知排障场景；2、提取 traceId；
        // 3、继续查询关联应用和完整日志。
        QueryLogToolRequest request = new QueryLogToolRequest();
        request.setQuery("log.level = 'ERROR'");
        request.setAppId("main.bangumi.player-gateway");
        request.setEnv("uat");
        request.setFromTime("now-1h");
        request.setToTime("now");
        request.setPage(1);
        request.setPageSize(50);

        var logs = service.queryLogs(request.getQuery(), request.getAppId(), request.getFromTime(),
            request.getToTime(), request.getEnv(), 1, 50);
        String traceId = logs.path("data").path("logs").get(0).path("traceId").asText();

        assertThat(logs.path("data").path("total").asInt()).isPositive();
        assertThat(service.queryTraceApps(traceId).path("data").path("appData").size()).isPositive();
        assertThat(service.queryTraceLogs(traceId, List.of(), null).path("data").path("logs").size())
            .isPositive();
    }

    @Test
    void shouldReturnMockResultsForRedisMoniAndPaladin() {
        // 1、查询 Redis 集群和值；2、查询 Moni 指标；3、按环境和机房查询 Paladin 配置。
        assertThat(service.queryRedisClusters("main.bangumi.season-service").path(0).path("id").asInt())
            .isEqualTo(1001);
        assertThat(service.queryRedisValue(1001, "get", "season:detail:41410").asText())
            .contains("seasonId");
        assertThat(service.queryRedisValue(1001, "mget", "season:detail:41410 season:missing").asText())
            .startsWith("1) ").contains("2) (nil)");
        assertThat(service.queryRedisValue(1001, "ping", "").asText()).isEqualTo("PONG");
        assertThat(service.queryMoni("2026-06-24 09:00", "2026-06-24 10:00", "ogv.ogv.card", "prod",
            "sh001", null, null, null, null, List.of(), null, 20).path("data").path("result").size())
            .isPositive();
        assertThat(service.queryPaladinConfig("main.bangumi.player-gateway", "prod", "sh001")
            .path("data").size()).isPositive();
    }

    @Test
    void shouldCoverPythonEvaluationTraceCases() {
        // 1、逐个查询评测 TraceId；2、核对关键证据；3、确认缺失 Trace 返回可解释空结果。
        Map<String, String> expectedEvidence = Map.ofEntries(
            Map.entry("pgv3-20260805-catalog-0010", "getOptiTryWatchGroup"),
            Map.entry("pgv3-20260805-catalog-0046", "downstream_timeout"),
            Map.entry("pgv3-20260805-s05-m5921", "VIP_PLAY"),
            Map.entry("pgv3-20260805-s09-m5922", "CAN_WATCH_PAY"),
            Map.entry("pgv3-20260805-area-cn-mismatch", "AREA_LIMIT"),
            Map.entry("pgv3-20260805-catalog-0002", "解析失败"),
            Map.entry("pgv3-20260805-catalog-0005", "getGroupAlgorithm"),
            Map.entry("pgv3-20260805-catalog-0022", "getCouponInfo"),
            Map.entry("pgv3-20260805-catalog-0025", "vipDetail"),
            Map.entry("pgv3-20260805-catalog-0077", "buildDashItemList"),
            Map.entry("pgv3-20260805-catalog-0092", "TaishanDao"),
            Map.entry("pgv3-20260805-catalog-0233", "profile timeout"),
            Map.entry("pgv3-20260805-s17-m5921", "region:HMT"),
            Map.entry("pgv3-20260805-s21-m5922", "region:HMT"),
            Map.entry("pgv3-20260805-s29-m5921", "season_type:4"),
            Map.entry("pgv3-20260805-s45-m5922", "season_type:4"),
            Map.entry("pgv3-20260805-s06-m5922", "VIP_PLAY"),
            Map.entry("pgv3-20260805-s33-m5922", "CAN_WATCH_PAY"),
            Map.entry("pgv3-20260805-s41-m5921", "region:HMT"),
            Map.entry("pgv3-20260805-s01-m5920", "CAN_WATCH_FREE"));
        expectedEvidence.forEach((traceId, evidence) -> {
            JsonNode result = service.queryTraceLogs(traceId, List.of(), null);
            assertThat(result.path("data").path("logs").size()).as(traceId).isPositive();
            assertThat(result.path("data").path("logs").toString()).as(traceId).contains(evidence);
        });

        List<String> missingTraceIds = List.of("pgv3-eval-missing-dev-001", "pgv3-eval-missing-test-001",
            "view-eval-missing-test-002", "pay-eval-missing-test-003", "follow-eval-missing-test-004");
        missingTraceIds.forEach(traceId -> assertThat(service.queryTraceLogs(traceId, List.of(), null)
            .path("data").path("logs").size()).as(traceId).isZero());
    }
}
