package com.aiagent.eval.devops;

import static org.assertj.core.api.Assertions.assertThat;

import com.aiagent.mcp.client.DevopsMockDataService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Java 侧排障端到端评测数据契约和核心证据测试。 */
class DevopsEndToEndEvaluationTests {

    private static final Map<String, String> PYTHON_TO_JAVA_TOOL_NAMES = Map.ofEntries(
        Map.entry("find_service_entry", "findServiceEntry"),
        Map.entry("query_log", "query_log"),
        Map.entry("query_trace_id_by_condition", "query_trace_id_by_condition"),
        Map.entry("query_app_list_by_tracelog", "query_app_list_by_tracelog"),
        Map.entry("query_log_list_by_tracelog", "query_log_list_by_tracelog"),
        Map.entry("query_navigator_rate_limit_rules", "query_navigator_rate_limit_rules"),
        Map.entry("query_redis_cluster_by_app_id", "query_redis_cluster_by_app_id"),
        Map.entry("query_redis_value_by_redis_key", "query_redis_value_by_redis_key"),
        Map.entry("query_moni", "query_moni"),
        Map.entry("query_moni_http", "query_moni_http"),
        Map.entry("query_service_release_history", "query_service_release_history"),
        Map.entry("query_paladin_config", "query_paladin_config"),
        Map.entry("search_code", "search_code"),
        Map.entry("read_code_file", "read_code_file"));

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final DevopsMockDataService mockDataService = new DevopsMockDataService(objectMapper);

    @Test
    void shouldLoadPythonCasesAndSuitesWithJavaToolMapping() throws IOException {
        // 1、读取 Python 的 cases 和 suites；2、检查套件引用完整；3、校验工具名称映射存在。
        JsonNode cases = read("cases.json");
        JsonNode suites = read("suites.json");
        Map<String, JsonNode> caseById = indexCases(cases.path("cases"));
        JsonNode entryCases = read("入口服务端到端开发集.json").path("cases");
        caseById.putAll(indexCases(entryCases));
        JsonNode blindCases = read("盲测新增开发集/公开题面.json").path("cases");
        caseById.putAll(indexCases(blindCases));

        assertThat(caseById).hasSize(49);
        for (JsonNode suite : suites.path("suites")) {
            for (JsonNode caseId : suite.path("case_ids")) {
                assertThat(caseById).containsKey(caseId.asText());
            }
        }
        for (JsonNode item : cases.path("cases")) {
            for (JsonNode tool : item.path("required_tools")) {
                assertThat(PYTHON_TO_JAVA_TOOL_NAMES).containsKey(tool.asText());
            }
        }
        JsonNode blindAnswers = read("盲测新增开发集/私有判定.json").path("cases");
        for (JsonNode item : blindAnswers) {
            for (JsonNode tool : item.path("required_tools")) {
                assertThat(PYTHON_TO_JAVA_TOOL_NAMES).containsKey(tool.asText());
            }
        }
    }

    @Test
    void shouldLoadEntryDevelopmentSuiteAndReturnEvidence() throws IOException {
        // 1、读取入口开发集；2、按评测条件查询 Java Mock；
        // 3、确认每个案例都有可追踪证据。
        JsonNode entryCases = read("入口服务端到端开发集.json").path("cases");
        assertThat(entryCases).hasSize(5);
        for (JsonNode item : entryCases) {
            assertThat(item.path("required_tools")).isNotEmpty();
            assertThat(item.path("expected_entry_service").asText()).isNotBlank();
        }

        assertTraceEvidence("mid = '5918'", "main.bangumi.player-gateway", "prod", "VIP_EXPIRED");
        assertTraceEvidence("mid = '5919' and path ~ 'play'", "main.bangumi.player-gateway", "prod",
            "COUPON_SCOPE_NOT_SUPPORTED");
        assertTraceEvidence("log.msg ~ 'guess feed result empty'", "ogv.ogv.app-page", "pre",
            "DEADLINE_EXCEEDED");
        assertTraceEvidence("log.msg ~ 'rank jump request received'", "main.bangumi.player-gateway", "prod",
            "LATEST_EPISODE");
        assertTraceEvidence("log.msg ~ 'baseline view assembler failed'", "open.bangumi.view-gateway", "uat",
            "NullPointerException");
    }

    @Test
    void shouldReturnEvidenceForPythonTraceCasesAndEmptyMissingCases() {
        // 1、逐个查询 Python 评测 Trace；2、核对关键证据；3、确认缺失 Trace 返回空结果。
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
            JsonNode result = mockDataService.queryTraceLogs(traceId, List.of(), null);
            assertThat(result.path("data").path("logs").size()).as(traceId).isPositive();
            assertThat(result.path("data").path("logs").toString()).as(traceId).contains(evidence);
        });

        List<String> missingTraceIds = List.of("pgv3-eval-missing-dev-001", "pgv3-eval-missing-test-001",
            "view-eval-missing-test-002", "pay-eval-missing-test-003", "follow-eval-missing-test-004");
        missingTraceIds.forEach(traceId -> assertThat(mockDataService.queryTraceLogs(traceId, List.of(), null)
            .path("data").path("logs").size()).as(traceId).isZero());
    }

    private Map<String, JsonNode> indexCases(JsonNode cases) {
        Map<String, JsonNode> result = new HashMap<>();
        for (JsonNode item : cases) {
            result.put(item.path("case_id").asText(), item);
        }
        return result;
    }

    private JsonNode read(String name) throws IOException {
        Path path = Path.of(System.getProperty("aiagent.eval.dir", ".")).resolve(name);
        assertThat(Files.exists(path)).as("评测资源不存在: " + path).isTrue();
        return objectMapper.readTree(Files.newInputStream(path));
    }

    private void assertTraceEvidence(String query, String appId, String env, String evidence) {
        JsonNode traces = mockDataService.queryTraceIds(query, appId, "now-1h", "now", env, 1, 20);
        assertThat(traces.path("data").path("logs")).isNotEmpty();
        String traceId = traces.path("data").path("logs").get(0).path("log.trace_id").asText();
        JsonNode logs = mockDataService.queryTraceLogs(traceId, List.of(), null);
        assertThat(logs.path("data").path("logs").toString()).contains(evidence);
    }
}
