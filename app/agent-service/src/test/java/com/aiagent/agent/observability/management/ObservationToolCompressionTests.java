package com.aiagent.agent.observability.management;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

/** TC-01至TC-07使用完整DDL和真实MySQL核对聚合，不接触运行环境及执行主线。 */
@Testcontainers(disabledWithoutDocker = true)
class ObservationToolCompressionTests {
    private static final String TENANT = "tool-compression-test";
    private static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");
    private static final Map<String, String> RANGE = Map.of("from", FROM.toString(),
        "to", FROM.plusSeconds(86400).toString());
    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.0")
        .withDatabaseName("tool_compression_test").withUsername("observation_test")
        .withPassword(UUID.randomUUID().toString()).withInitScript("db/agent-service-schema.sql");
    @TempDir
    Path directory;
    private JdbcTemplate jdbc;
    private ObservationMetricRepository metrics;
    private ObservationTaskRepository tasks;
    private final ObservationAdmin admin = new ObservationAdmin(1, "工具压缩观察员", TENANT, "test-hash");

    /** 1、创建独立数据库连接；2、清空本容器样本；3、建立只用于测试的游标密钥。 */
    @BeforeEach
    void initialize() throws Exception {
        String url = MYSQL.getJdbcUrl();
        url += url.contains("?") ? "&serverTimezone=UTC" : "?serverTimezone=UTC";
        jdbc = new JdbcTemplate(new DriverManagerDataSource(url, MYSQL.getUsername(), MYSQL.getPassword()));
        for (String table : List.of("task_stage_observation", "model_call_observation", "tool_execution",
            "agent_task", "conversation")) {
            jdbc.update("DELETE FROM " + table);
        }
        Path key = directory.resolve("cursor-key");
        Files.writeString(key, ObservationCrypto.token());
        ObservationProperties properties = new ObservationProperties();
        properties.setCursorKeyFile(key.toString());
        tasks = new ObservationTaskRepository(jdbc, new ObservationCursor(properties));
        metrics = new ObservationMetricRepository(jdbc);
    }

    /** TC-01：预检终态不进入分母，UNKNOWN参与确认成功率但保持不完整提示。 */
    @Test
    void mixedToolStatesUseOnlyExecutedTerminalCalls() {
        String task = task(TENANT, 0, 100, 1);
        tool(task, "success", "SUCCEEDED", 1, 2);
        tool(task, "failure", "FAILED", 3, 4);
        tool(task, "timeout", "TIMEOUT", 5, 6);
        tool(task, "unknown", "UNKNOWN", 7, 8);
        tool(task, "rejected", "REJECTED", null, 9);
        tool(task, "cancelled", "CANCELLED", null, 10);
        tool(task, "active", "RUNNING", 11, null);
        tool(task, "pending", "PENDING", null, null);
        Map<String, Object> rate = overviewMetric("toolExecutionSuccessRate");
        assertThat(rate).containsEntry("numerator", 1L).containsEntry("denominator", 4L)
            .containsEntry("value", 0.25).containsEntry("state", "PARTIAL").containsEntry("missingCount", 0L);
        Map<String, Object> summary = object(tasks.summary(admin, task), "toolSummary");
        assertThat(summary).containsEntry("callCount", 8L).containsEntry("succeededCount", 1L)
            .containsEntry("nonSuccessCount", 5L);
        assertThat(object(summary, "executionSuccessRate")).containsEntry("denominator", 4L);
        Map<String, Object> ranking = ranking().get(0);
        assertThat(((Number) ranking.get("executionCount")).longValue()).isEqualTo(4L);
        assertThat(((Number) ranking.get("executionSucceeded")).longValue()).isEqualTo(1L);
        assertThat(object(ranking, "executionSuccessRate")).containsEntry("value", 0.25);
    }

    /** TC-02：空调用和全部执行前拒绝、取消都没有可展示的百分比样本。 */
    @Test
    void noExecutedSamplesDoNotBecomeZeroPercent() {
        String task = task(TENANT, 0, 100, 1);
        assertThat(overviewMetric("toolExecutionSuccessRate"))
            .containsEntry("value", null).containsEntry("state", "NO_DATA");
        tool(task, "rejected", "REJECTED", null, 1);
        tool(task, "cancelled", "CANCELLED", null, 2);
        assertThat(overviewMetric("toolExecutionSuccessRate"))
            .containsEntry("value", null).containsEntry("denominator", 0L).containsEntry("state", "NO_DATA");
    }

    /** TC-02：缺开始的历史成功和UNKNOWN不能成为已核对样本，也不能被解释为完整。 */
    @Test
    void missingExecutionStartRemainsPartialWithoutFalseZero() {
        String task = task(TENANT, 0, 100, 1);
        tool(task, "legacy", "SUCCEEDED", null, 1);
        tool(task, "unknown", "UNKNOWN", null, 2);
        assertThat(overviewMetric("toolExecutionSuccessRate")).containsEntry("value", null)
            .containsEntry("state", "PARTIAL").containsEntry("missingCount", 2L)
            .containsEntry("denominator", 0L);
    }

    /** TC-03：按调用完成窗口、工具和租户筛选，重复调用不会生成重复任务。 */
    @Test
    void executionDrilldownUsesCallWindowAndDeduplicatesTasks() {
        String matched = task(TENANT, -100, 100, 1);
        tool(matched, "first", "SUCCEEDED", -2, 2);
        tool(matched, "second", "FAILED", 1, 3);
        String rejected = task(TENANT, 0, 100, 1);
        tool(rejected, "rejected", "REJECTED", null, 4);
        String active = task(TENANT, 0, 100, 1);
        tool(active, "active", "RUNNING", 1, null);
        String foreign = task("other-tenant", 0, 100, 1);
        tool(foreign, "foreign", "SUCCEEDED", 1, 3);
        String outside = task(TENANT, -100, 100, 1);
        tool(outside, "outside", "SUCCEEDED", -3, -1);
        tool(outside, "boundary", "SUCCEEDED", 2, 86400);
        Map<String, String> input = executionRange();
        input.put("toolName", "test_tool");
        List<Map<String, Object>> items = items(tasks.tasks(admin, input));
        assertThat(items).hasSize(1);
        assertThat(items.get(0)).containsEntry("id", matched).containsEntry("status", "COMPLETED")
            .containsEntry("matchedNodeId", "tool:second");
        input.put("timeField", "STARTED_AT");
        assertThat(items(tasks.tasks(admin, input))).noneMatch(row -> active.equals(row.get("id")));
        input.put("toolName", "other_tool");
        assertThat(items(tasks.tasks(admin, input))).isEmpty();
    }

    /** TC-03：实际执行开关绑定游标和审计，非法布尔值或非工具来源直接拒绝。 */
    @Test
    void executionFilterBindsCursorAuditAndValidation() {
        String first = task(TENANT, 0, 100, 1);
        String second = task(TENANT, 0, 100, 1);
        tool(first, "first", "SUCCEEDED", 1, 2);
        tool(second, "second", "FAILED", 2, 3);
        Map<String, String> input = executionRange();
        input.put("size", "1");
        String cursor = tasks.tasks(admin, input).get("nextCursor").toString();
        input.put("cursor", cursor);
        assertThat(items(tasks.tasks(admin, input))).hasSize(1);
        input.put("executionOnly", "false");
        assertThatThrownBy(() -> tasks.tasks(admin, input)).isInstanceOf(ObservationException.class);
        assertThatThrownBy(() -> new ObservationRange(Map.of("executionOnly", "true")))
            .isInstanceOf(ObservationException.class);
        input.remove("cursor");
        input.put("executionOnly", "yes");
        assertThatThrownBy(() -> new ObservationRange(input)).isInstanceOf(ObservationException.class);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/admin/observability/tasks");
        request.addParameter("executionOnly", "true");
        String before = ObservationRequestAudit.target(request);
        request.setParameter("executionOnly", "false");
        assertThat(ObservationRequestAudit.target(request)).isNotEqualTo(before);
    }

    /** TC-04：只有明确全部轮次未触发才能显示未触发，legacy未知覆盖保持未采集或不完整。 */
    @Test
    void notAppliedRequiresExplicitCoverageOfEveryPreparationRound() {
        String complete = task(TENANT, 0, 100, 2);
        stage(complete, "skip-a", 1, "NOT_APPLICABLE", null, null, null);
        stage(complete, "skip-b", 2, "NOT_APPLICABLE", null, null, null);
        assertThat(compression(complete)).containsEntry("state", "NOT_APPLICABLE")
            .containsEntry("triggerCount", 0L).containsEntry("totalDurationMs", null);
        String empty = task(TENANT, 0, 100, 0);
        assertThat(compression(empty)).containsEntry("state", "NOT_COLLECTED")
            .containsEntry("triggerCount", null).containsEntry("totalDurationMs", null);
        String legacy = task(TENANT, 0, 100, 0);
        stage(legacy, null, null, "NOT_APPLICABLE", null, null, 0L);
        assertThat(compression(legacy)).containsEntry("state", "PARTIAL").containsEntry("triggerCount", null);
        String missingRound = task(TENANT, 0, 100, 2);
        stage(missingRound, "only-round", 1, "NOT_APPLICABLE", null, null, null);
        assertThat(compression(missingRound)).containsEntry("state", "PARTIAL")
            .containsEntry("triggerCount", null).containsEntry("missingCount", 1L);
    }

    /** TC-05和TC-07：失败压缩同样有时间成本，内部摘要模型耗时不能再次累计。 */
    @Test
    void completedCompressionTotalsIncludeFailuresWithoutNestedModelDoubleCount() {
        String task = task(TENANT, 0, 100, 2);
        stage(task, "compress-a", 1, "SUCCEEDED", 10, 20, 10000L);
        stage(task, "compress-b", 2, "FAILED", 30, 35, 5000L);
        jdbc.update("INSERT INTO model_call_observation(call_id,tenant_id,task_id,purpose,status,usage_source,"
            + "duration_ms,started_at,completed_at,updated_at) "
            + "VALUES(?,?,?,'CONTEXT_SUMMARY','SUCCEEDED','UNAVAILABLE',9000,?,?,?)", UUID.randomUUID().toString(),
            TENANT, task, at(11), at(20), at(20));
        Map<String, Object> result = compression(task);
        assertThat(result).containsEntry("state", "OK").containsEntry("triggerCount", 2L)
            .containsEntry("completedCount", 2L).containsEntry("totalDurationMs", 15000L)
            .containsEntry("missingCount", 0L).containsEntry("firstNodeId", "stage:compress-a");
        assertThat(object(result, "durationRatio")).containsEntry("value", 0.15)
            .containsEntry("numerator", 15000L).containsEntry("state", "OK");
        assertThat(compression(task)).containsEntry("triggerCount", 2L).containsEntry("totalDurationMs", 15000L);
    }

    /** TC-04和TC-06：准备失败可以先于主请求，显式准备轮次仍可覆盖，轮次中断不能漏报。 */
    @Test
    void preparationRoundsRemainAuthoritativeBeforeMainModelStarts() {
        String beforeModel = task(TENANT, 0, 100, 0);
        stage(beforeModel, "prepare-only", 1, "FAILED", 1, 3, 2000L);
        assertThat(compression(beforeModel)).containsEntry("state", "OK").containsEntry("triggerCount", 1L)
            .containsEntry("totalDurationMs", 2000L).containsEntry("missingCount", 0L);
        String skippedRound = task(TENANT, 0, 100, 0);
        stage(skippedRound, "round-one", 1, "NOT_APPLICABLE", null, null, null);
        stage(skippedRound, "round-three", 3, "SUCCEEDED", 10, 11, 1000L);
        assertThat(compression(skippedRound)).containsEntry("state", "PARTIAL")
            .containsEntry("totalDurationMs", 1000L).containsEntry("missingCount", 1L);
    }

    /** TC-03：压缩事实必须同时绑定可信租户和任务，不混入错误租户记录。 */
    @Test
    void compressionAggregationChecksTenantAndTaskTogether() {
        String task = task(TENANT, 0, 100, 1);
        stage(task, "trusted", 1, "SUCCEEDED", 1, 2, 1000L);
        stage(task, "foreign", 2, "SUCCEEDED", 3, 4, 1000L);
        jdbc.update("UPDATE task_stage_observation SET tenant_id='other-tenant' WHERE node_id='foreign'");
        assertThat(compression(task)).containsEntry("triggerCount", 1L).containsEntry("totalDurationMs", 1000L)
            .containsEntry("state", "OK");
        ObservationAdmin other = new ObservationAdmin(2, "其他观察员", "other-tenant", "other-hash");
        assertThatThrownBy(() -> tasks.summary(other, task)).isInstanceOf(ObservationException.class);
    }

    /** TC-05：旧记录仍用id稳定定位，未知轮次保留已知累计但不能声称完整。 */
    @Test
    void legacyCompressionKeepsKnownCostAndStableFocusId() {
        String task = task(TENANT, 0, 100, 1);
        stage(task, null, null, "SUCCEEDED", 1, 3, 2000L);
        Long id = jdbc.queryForObject("SELECT id FROM task_stage_observation WHERE task_id=?", Long.class, task);
        Map<String, Object> result = compression(task);
        assertThat(result).containsEntry("state", "PARTIAL").containsEntry("totalDurationMs", 2000L)
            .containsEntry("firstNodeId", "stage:" + id);
        assertThat(object(result, "durationRatio")).containsEntry("value", null);
    }

    /** TC-06：执行中不算丢终态，任务终态后仍RUNNING才记录缺口。 */
    @Test
    void activeCompressionAndLostTerminalStateRemainDifferent() {
        String running = task(TENANT, 0, null, 2);
        stage(running, "done", 1, "SUCCEEDED", 1, 3, 2000L);
        stage(running, "active", 2, "RUNNING", 4, null, null);
        Map<String, Object> active = compression(running);
        assertThat(active).containsEntry("state", "PARTIAL").containsEntry("activeCount", 1L)
            .containsEntry("completedCount", 1L).containsEntry("missingCount", 0L)
            .containsEntry("totalDurationMs", 2000L);
        assertThat(object(active, "durationRatio")).containsEntry("value", null);
        jdbc.update("UPDATE agent_task SET status='COMPLETED',completed_at=? WHERE id=?", at(100), running);
        assertThat(compression(running)).containsEntry("activeCount", 0L).containsEntry("missingCount", 1L)
            .containsEntry("completedCount", 1L).containsEntry("totalDurationMs", 2000L);
    }

    /** TC-06：缺端点、负耗时、倒置和越界记录均不进入已完成累计。 */
    @Test
    void invalidEndpointsAndDurationsDoNotProduceKnownTotals() {
        String task = task(TENANT, 0, 100, 5);
        stage(task, "missing-start", 1, "SUCCEEDED", null, 5, 1000L);
        stage(task, "missing-end", 2, "FAILED", 10, null, 1000L);
        stage(task, "negative", 3, "SUCCEEDED", 20, 21, -1L);
        stage(task, "reversed", 4, "SUCCEEDED", 30, 29, 1000L);
        stage(task, "outside", 5, "SUCCEEDED", 99, 101, 2000L);
        Map<String, Object> result = compression(task);
        assertThat(result).containsEntry("state", "PARTIAL").containsEntry("triggerCount", 5L)
            .containsEntry("completedCount", 0L).containsEntry("missingCount", 5L)
            .containsEntry("totalDurationMs", null);
        assertThat(object(result, "durationRatio")).containsEntry("value", null);
    }

    /** TC-07：累计超过任务总耗时保持已知部分并提示矛盾，不截成百分之百。 */
    @Test
    void impossibleRatioIsNotClamped() {
        String task = task(TENANT, 0, 10, 2);
        stage(task, "overlap-a", 1, "SUCCEEDED", 0, 8, 8000L);
        stage(task, "overlap-b", 2, "SUCCEEDED", 2, 10, 8000L);
        Map<String, Object> result = compression(task);
        assertThat(result).containsEntry("state", "PARTIAL").containsEntry("totalDurationMs", 16000L)
            .containsEntry("missingCount", 1L);
        assertThat(object(result, "durationRatio")).containsEntry("value", null);
        String zero = task(TENANT, 0, 0, 1);
        stage(zero, "zero", 1, "SUCCEEDED", 0, 0, 0L);
        assertThat(compression(zero)).containsEntry("state", "PARTIAL");
        assertThat(object(compression(zero), "durationRatio")).containsEntry("value", null);
    }

    /** 来源完整性：工具采集缺口必须同时覆盖顶层成功率和排名内部成功率。 */
    @Test
    void toolCaptureGapPropagatesToRankingMetrics() {
        String task = task(TENANT, 0, 100, 1);
        tool(task, "success", "SUCCEEDED", 1, 2);
        RuntimeObservationRecorder recorder = mock(RuntimeObservationRecorder.class);
        when(recorder.writeFailures()).thenReturn(1L);
        metrics.setRecorder(recorder);
        assertThat(overviewMetric("toolExecutionSuccessRate")).containsEntry("state", "PARTIAL");
        assertThat(object(ranking().get(0), "executionSuccessRate")).containsEntry("state", "PARTIAL");
    }

    /** 来源失败：保留其他摘要，工具和压缩均返回未知，不能伪造零计数。 */
    @Test
    void sourceFailuresRemainUnknownAndKeepResponseTypesStable() {
        String task = task(TENANT, 0, 100, 1);
        jdbc.execute("RENAME TABLE tool_execution TO unavailable_tool_execution");
        try {
            assertThat(overviewMetric("toolExecutionSuccessRate")).containsEntry("value", null)
                .containsEntry("state", "UNAVAILABLE").containsEntry("unit", "ratio");
            assertThat(ranking()).isEmpty();
            assertThat(object(tasks.summary(admin, task), "toolSummary")).containsEntry("callCount", null);
        } finally {
            jdbc.execute("RENAME TABLE unavailable_tool_execution TO tool_execution");
        }
        jdbc.execute("RENAME TABLE task_stage_observation TO unavailable_stage_observation");
        try {
            assertThat(compression(task)).containsEntry("state", "UNAVAILABLE")
                .containsEntry("triggerCount", null).containsEntry("totalDurationMs", null);
        } finally {
            jdbc.execute("RENAME TABLE unavailable_stage_observation TO task_stage_observation");
        }
    }

    /** 建立可信租户任务，时间均为明确UTC绝对时刻，轮次数用于覆盖核对。 */
    private String task(String tenant, int start, Integer end, int rounds) {
        String id = UUID.randomUUID().toString();
        String conversation = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO conversation(id,tenant_id,user_id,title,status,created_at,updated_at) "
            + "VALUES(?,?,'test-user','工具压缩测试','ACTIVE',?,?)", conversation, tenant, at(start), at(start));
        jdbc.update("INSERT INTO agent_task(id,conversation_id,tenant_id,user_id,user_message_id,assistant_message_id,"
            + "status,system_prompt_hash,system_prompt_content,heartbeat_deadline_at,started_at,completed_at,"
            + "updated_at,mode_snapshot,model_request_count) "
            + "VALUES(?,?,?,'test-user',1,2,?,?,'测试提示词',?,?,?,?,'PROBLEM',?)", id, conversation, tenant,
            end == null ? "RUNNING" : "COMPLETED", ObservationCrypto.hash("测试提示词"), at(100), at(start), at(end),
            at(end == null ? start : end), rounds);
        return id;
    }

    /** 工具样本允许开始与完成独立为空，覆盖预检、历史缺口和执行中。 */
    private void tool(String task, String call, String status, Integer start, Integer end) {
        jdbc.update("INSERT INTO tool_execution(task_id,tool_call_id,idempotency_key,tool_name,status,"
            + "started_at,completed_at,created_at,updated_at) VALUES(?,?,?,'test_tool',?,?,?,?,?)", task, call,
            ObservationCrypto.hash(task + call), status, at(start), at(end), at(0), at(end == null ? 0 : end));
    }

    /** 压缩事实只写阶段元数据，旧节点标识和轮次按真实缺失保持为空。 */
    private void stage(String task, String node, Integer round, String status, Integer start,
        Integer end, Long duration) {
        jdbc.update("INSERT INTO task_stage_observation(tenant_id,task_id,node_id,stage_type,status,model_round,"
            + "started_at,completed_at,duration_ms,created_at,updated_at) "
            + "VALUES(?,?,?,'CONTEXT_COMPRESS',?,?,?,?,?,?,?)", TENANT, task, node, status, round, at(start), at(end),
            duration, at(start == null ? 0 : start), at(end == null ? 0 : end));
    }

    /** 固定成功率下钻参数，切换时间字段仍必须保留终态边界。 */
    private Map<String, String> executionRange() {
        Map<String, String> input = new HashMap<>(RANGE);
        input.put("source", "TOOL");
        input.put("timeField", "COMPLETED_AT");
        input.put("executionOnly", "true");
        return input;
    }

    /** 只读取管理API公开的摘要，验证与真实页面相同的数据链路。 */
    private Map<String, Object> compression(String task) {
        return object(tasks.summary(admin, task), "compression");
    }

    /** 从真实总览读取新增指标，避免测试绕过来源完整性逻辑。 */
    private Map<String, Object> overviewMetric(String key) {
        return object(object(metrics.overview(admin, RANGE), "metrics"), key);
    }

    /** 排名数组在来源失败时仍保持类型稳定。 */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> ranking() {
        return (List<Map<String, Object>>) object(metrics.overview(admin, RANGE), "metrics").get("toolRanking");
    }

    /** 测试只转换已知契约对象，不读取任意工具正文。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> object(Map<String, Object> input, String key) {
        return (Map<String, Object>) input.get(key);
    }

    /** 提取分页任务，检查去重和游标链路。 */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> items(Map<String, Object> page) {
        return (List<Map<String, Object>>) page.get("items");
    }

    /** 测试时间以固定UTC基准加偏移，空值保持真实缺口。 */
    private Timestamp at(Integer seconds) {
        return seconds == null ? null : Timestamp.from(FROM.plusSeconds(seconds));
    }
}
