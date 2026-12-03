package com.aiagent.agent.observability.management;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

/** 独立MySQL验证真实SQL、分页和授权边界，不调用模型或修改运行环境。 */
@Testcontainers(disabledWithoutDocker = true)
class ObservationTimelineDatabaseTests {
    private static final String TENANT = "timeline-tenant";
    private static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");
    private static final Map<String, String> RANGE = Map.of("from", FROM.toString(),
        "to", FROM.plusSeconds(86400).toString());
    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.0")
        .withDatabaseName("timeline_test").withUsername("timeline_test")
        .withPassword(UUID.randomUUID().toString()).withInitScript("db/agent-service-schema.sql");
    @TempDir
    Path directory;
    private JdbcTemplate jdbc;
    private ObservationTaskRepository tasks;
    private final ObservationAdmin admin = new ObservationAdmin(1, "观察员", TENANT, "test-hash");

    /** 每个案例清理自己的容器数据，游标密钥只用于本次隔离测试。 */
    @BeforeEach
    void initialize() throws Exception {
        String url = MYSQL.getJdbcUrl() + "&serverTimezone=UTC";
        if (!MYSQL.getJdbcUrl().contains("?")) {
            url = MYSQL.getJdbcUrl() + "?serverTimezone=UTC";
        }
        jdbc = new JdbcTemplate(new DriverManagerDataSource(url, MYSQL.getUsername(), MYSQL.getPassword()));
        jdbc.update("DELETE FROM task_stage_observation");
        jdbc.update("DELETE FROM tool_batch_observation");
        jdbc.update("DELETE FROM task_observation");
        jdbc.update("DELETE FROM model_call_observation");
        jdbc.update("DELETE FROM agent_event");
        jdbc.update("DELETE FROM tool_execution");
        jdbc.update("DELETE FROM agent_task");
        jdbc.update("DELETE FROM conversation");
        Path key = directory.resolve("cursor-key");
        Files.writeString(key, ObservationCrypto.token());
        ObservationProperties properties = new ObservationProperties();
        properties.setCursorKeyFile(key.toString());
        tasks = new ObservationTaskRepository(jdbc, new ObservationCursor(properties));
    }

    /** 生成结束早于SSE写出仍保留两个独立事实，未执行压缩不生成伪节点。 */
    @Test
    void timelineKeepsRoundBarrierAndFirstAnswerFacts() {
        String task = task("complete", TENANT, -10, 20);
        model(task, 1, "SUCCEEDED", 1, 3);
        model(task, 2, "SUCCEEDED", 10, 14);
        tool(task, "call-a", "FAILED", 4, 7);
        batch(task);
        jdbc.update("INSERT INTO task_observation(task_id,tenant_id,first_answer_ms,first_answer_at,updated_at) "
            + "VALUES(?,?,31000,?,?)", task, TENANT, at(21), at(21));
        stage(task, "NOT_APPLICABLE", 1);
        List<Map<String, Object>> nodes = items(tasks.timeline(admin, task, Map.of()));
        assertThat(node(nodes, "model:2")).containsEntry("modelRound", 2);
        assertThat(node(nodes, "tool:call-a")).containsEntry("parentId", "batch:1");
        assertThat(node(nodes, "append:1")).containsEntry("startedAt", FROM.plusSeconds(9).toString());
        assertThat(node(nodes, "answer:first")).containsEntry("startedAt", FROM.plusSeconds(21).toString());
        assertThat(nodes).noneMatch(row -> "CONTEXT_COMPRESS".equals(row.get("kind")));
        assertThat(tasks.summary(admin, task).get("task"))
            .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
            .containsEntry("firstAnswerMs", 31000L).containsEntry("toolCallCount", 1L)
            .containsEntry("totalTokens", new java.math.BigDecimal("30"));
    }

    /** 一页一个节点验证稳定排序、完整遍历和末页直接定位；首项没有全量加载。 */
    @Test
    void pagesAreBoundedUniqueAndFocusCanLocateLastNode() {
        String task = task("pages", TENANT, 0, 30);
        model(task, 1, "SUCCEEDED", 2, 3);
        tool(task, "same-time-a", "SUCCEEDED", 5, 8);
        tool(task, "same-time-b", "SUCCEEDED", 5, 8);
        batch(task);
        Map<String, String> query = new HashMap<>(Map.of("size", "1", "focusId", "task:end"));
        Map<String, Object> page = tasks.timeline(admin, task, query);
        assertThat(items(page)).hasSize(1);
        assertThat(page.get("focusedNode")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
            .containsEntry("id", "task:end");
        List<String> ids = new ArrayList<>();
        String snapshot = page.get("snapshotAt").toString();
        for (int remaining = 20; remaining > 0; remaining--) {
            items(page).forEach(row -> ids.add(row.get("id").toString()));
            assertThat(page.get("snapshotAt")).isEqualTo(snapshot);
            if (page.get("nextCursor") == null) {
                break;
            }
            query.put("cursor", page.get("nextCursor").toString());
            page = tasks.timeline(admin, task, query);
        }
        assertThat(ids).hasSize(7).doesNotHaveDuplicates().contains("tool:same-time-a", "tool:same-time-b");
    }

    /** 历史阶段不推测轮次和端点，明确标为PARTIAL；RUNNING没有结束不算缺口。 */
    @Test
    void missingHistoryAndRunningStagesKeepDifferentMeaning() {
        String task = task("history", TENANT, 0, null);
        stage(task, "SUCCEEDED", null);
        Map<String, Object> page = tasks.timeline(admin, task, Map.of());
        Map<String, Object> historical = items(page).stream().filter(n -> "CONTEXT_COMPRESS".equals(n.get("kind")))
            .findFirst().orElseThrow();
        assertThat(historical).containsEntry("startedAt", null).containsEntry("parentId", null);
        assertThat(historical.get("missingFields")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
            .contains("startedAt", "completedAt", "parentId");
        assertThat(page).containsEntry("state", "PARTIAL");
        jdbc.update("UPDATE task_stage_observation SET status='RUNNING',started_at=?,model_round=1 WHERE task_id=?",
            at(1), task);
        Map<String, Object> running = items(tasks.timeline(admin, task, Map.of())).get(1);
        assertThat(running).containsEntry("completedAt", null);
        assertThat(running.get("missingFields")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
            .doesNotContain("completedAt");
    }

    /** 同任务多个失败工具只返回一次，开始时间在窗口外的已完成任务仍能下钻。 */
    @Test
    void sourceDrilldownUsesCallWindowAndKeepsCompletedTasks() {
        String target = task("drill", TENANT, -86400, 40);
        tool(target, "failed-a", "REJECTED", null, 3);
        tool(target, "failed-b", "FAILED", 4, 5);
        String outside = task("outside", TENANT, 1, 30);
        tool(outside, "too-early", "FAILED", -10, -1);
        Map<String, String> input = query("source", "TOOL", "sourceStatus", "ABNORMAL",
            "timeField", "COMPLETED_AT");
        List<Map<String, Object>> rows = items(tasks.tasks(admin, input));
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0)).containsEntry("id", target).containsEntry("status", "COMPLETED")
            .containsEntry("matchedNodeId", "tool:failed-b");
        List<Map<String, Object>> complete = items(tasks.tasks(admin, query("timeField", "COMPLETED_AT")));
        assertThat(complete).extracting(row -> row.get("id")).contains(target, outside);
    }

    /** 游标必须绑定来源、工具、状态和时间口径；非法参数在SQL前受控拒绝。 */
    @Test
    void drilldownCursorBindsEveryFilterAndRejectsInvalidSource() {
        String first = task("first", TENANT, 0, 20);
        String second = task("second", TENANT, 1, 20);
        tool(first, "first-fail", "FAILED", 2, 3);
        tool(second, "second-fail", "FAILED", 4, 5);
        Map<String, String> input = query("source", "TOOL", "sourceStatus", "FAILED",
            "timeField", "COMPLETED_AT", "size", "1");
        Map<String, Object> firstPage = tasks.tasks(admin, input);
        assertThat(firstPage.get("nextCursor")).isNotNull();
        input.put("cursor", firstPage.get("nextCursor").toString());
        assertThat(items(tasks.tasks(admin, input))).hasSize(1);
        input.put("toolName", "different");
        assertThatThrownBy(() -> tasks.tasks(admin, input)).isInstanceOf(ObservationException.class);
        assertThatThrownBy(() -> tasks.tasks(admin, query("source", "OTHER")))
            .isInstanceOf(ObservationException.class);
        assertThatThrownBy(() -> tasks.tasks(admin, query("source", "MODEL", "sourceStatus", "REJECTED")))
            .isInstanceOf(ObservationException.class);
    }

    /** 对方租户的任务和节点不泄漏，同名工具标识始终限定在当前任务内部。 */
    @Test
    void focusAndSummaryRespectTenantAndDoNotExposePayloads() {
        String own = task("own", TENANT, 0, 10);
        String foreign = task("foreign", "other-tenant", 0, 10);
        tool(foreign, "foreign-only", "FAILED", 1, 2);
        assertThat(tasks.timeline(admin, own, Map.of("focusId", "tool:foreign-only")))
            .containsEntry("focusedNode", null);
        assertThatThrownBy(() -> tasks.timeline(admin, foreign, Map.of())).isInstanceOf(ObservationException.class);
        assertThatThrownBy(() -> tasks.summary(admin, foreign)).isInstanceOf(ObservationException.class);
        assertThatThrownBy(() -> tasks.timeline(admin, own, Map.of("size", "101")))
            .isInstanceOf(ObservationException.class);
        assertThatThrownBy(() -> tasks.timeline(admin, own, Map.of("focusId", "bad\ncontrol")))
            .isInstanceOf(ObservationException.class);
        assertThat(tasks.timeline(admin, own, Map.of()).toString()).doesNotContain("secret-prompt", "secret-args");
    }

    /** 只有实际关联到工具的检索才合并，空结果保持0而缺少数量保持null。 */
    @Test
    void searchDetailsUseExplicitToolAssociationWithoutDuplicateNode() {
        String task = task("search", TENANT, 0, 10);
        tool(task, "lookup", "SUCCEEDED", 1, 3);
        jdbc.update("INSERT INTO task_stage_observation(tenant_id,task_id,node_id,stage_type,status,"
            + "tool_call_id,result_count,created_at,started_at,completed_at) "
            + "VALUES(?,?,'search-node','KNOWLEDGE_SEARCH','SUCCEEDED','lookup',0,?,?,?)",
            TENANT, task, at(1), at(1), at(3));
        List<Map<String, Object>> nodes = items(tasks.timeline(admin, task, Map.of()));
        assertThat(nodes).noneMatch(row -> "KNOWLEDGE_SEARCH".equals(row.get("kind")));
        assertThat(node(nodes, "tool:lookup").get("details").toString())
            .contains("KNOWLEDGE_SEARCH", "\"resultCount\":0");
    }

    /** 模型统计与异常筛选同口径排除评测，不把工具异常混进模型异常。 */
    @Test
    void modelSummaryAndDrilldownExcludeEvaluation() {
        String task = task("models", TENANT, -86400, 10);
        model(task, 1, "FAILED", 1, 2);
        model(task, 2, "SUCCEEDED", 3, 4);
        jdbc.update("UPDATE model_call_observation SET purpose='EVALUATION' WHERE task_id=? AND model_round=2", task);
        ObservationMetricRepository metrics = new ObservationMetricRepository(jdbc);
        Map<?, ?> values = (Map<?, ?>) metrics.overview(admin, RANGE).get("metrics");
        assertThat(values.get("modelCallCount")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
            .containsEntry("value", 1L);
        List<Map<String, Object>> rows = items(tasks.tasks(admin,
            query("source", "MODEL", "sourceStatus", "ABNORMAL", "timeField", "COMPLETED_AT")));
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0)).containsEntry("matchedNodeId", "model:1");
    }

    /** 查询成功不能抵消采集失败，来源与时间线状态必须提示已有缺口。 */
    @Test
    void captureFailuresMarkSummaryAndTimelinePartial() {
        String task = task("capture-failure", TENANT, 0, 10);
        RuntimeObservationRecorder recorder = org.mockito.Mockito.mock(RuntimeObservationRecorder.class);
        org.mockito.Mockito.when(recorder.writeFailures()).thenReturn(1L);
        tasks.setRecorder(recorder);
        assertThat(tasks.timeline(admin, task, Map.of())).containsEntry("state", "PARTIAL");
        assertThat(tasks.summary(admin, task).get("sources").toString()).contains("PARTIAL");
    }

    /** 事件投影只能包含有限类型、阶段、错误码和投递时间，正文与秘密字段不能回传。 */
    @Test
    void eventProjectionDoesNotExposeRawEventData() {
        String task = task("safe-events", TENANT, 0, 10);
        jdbc.update("INSERT INTO agent_event(task_id,event_sequence,event_type,event_source,event_data,"
            + "publish_status,published_at,created_at) VALUES(?,1,'TASK_EVENT','HARNESS',"
            + "JSON_OBJECT('type','TASK_FAILED','stage','INIT','errorCode','MODEL_FAILED',"
            + "'answer','secret-answer','password','secret-password'),'PUBLISHED',?,?)", task, at(3), at(2));
        Map<String, Object> event = items(tasks.records(admin, task, Map.of("kind", "EVENT"))).get(0);
        assertThat(event).containsEntry("eventType", "TASK_FAILED").containsEntry("stage", "INIT")
            .containsEntry("errorClass", "MODEL_FAILED").containsEntry("publishedAt", FROM.plusSeconds(3).toString());
        assertThat(event.toString()).doesNotContain("secret-answer", "secret-password");
    }

    /** 工具标识可含分隔符，稳定节点的分页编码不能破坏原始调用关联。 */
    @Test
    void cursorKeepsOriginalToolCallIdsWithSeparators() {
        String task = task("separator", TENANT, 0, 10);
        tool(task, "a|original", "FAILED", 1, 3);
        tool(task, "b|original", "FAILED", 2, 4);
        Map<String, String> query = new HashMap<>(Map.of("size", "1", "focusId", "tool:b|original"));
        Map<String, Object> page = tasks.timeline(admin, task, query);
        List<String> ids = new ArrayList<>();
        while (true) {
            items(page).forEach(row -> ids.add(row.get("id").toString()));
            if (page.get("nextCursor") == null) {
                break;
            }
            query.put("cursor", page.get("nextCursor").toString());
            page = tasks.timeline(admin, task, query);
        }
        assertThat(ids).hasSize(4).doesNotHaveDuplicates().contains("tool:a|original", "tool:b|original");
    }

    /** 工具排序键使用不可变创建事实，PENDING转RUNNING后续页不能重复或遗漏。 */
    @Test
    void pendingToolStartDoesNotMoveItsPaginationPosition() {
        String task = task("pending-pages", TENANT, 0, null);
        tool(task, "pending", "PENDING", null, 1);
        jdbc.update("UPDATE tool_execution SET completed_at=NULL WHERE task_id=?", task);
        tool(task, "later", "SUCCEEDED", 2, 4);
        Map<String, String> query = new HashMap<>(Map.of("size", "2"));
        Map<String, Object> first = tasks.timeline(admin, task, query);
        assertThat(items(first)).extracting(row -> row.get("id")).containsExactly("task:start", "tool:pending");
        assertThat(node(items(first), "tool:pending").get("missingFields"))
            .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST).doesNotContain("startedAt");
        jdbc.update("UPDATE tool_execution SET status='RUNNING',started_at=? "
            + "WHERE task_id=? AND tool_call_id='pending'", at(5), task);
        query.put("cursor", first.get("nextCursor").toString());
        assertThat(items(tasks.timeline(admin, task, query))).extracting(row -> row.get("id"))
            .containsExactly("tool:later");
    }

    /** 预检拒绝仍计入调用分布，但不贡献执行耗时或伪造平均0ms。 */
    @Test
    void rejectedToolsDoNotContributeExecutionLatency() {
        String task = task("rejected-latency", TENANT, 0, 10);
        tool(task, "not-executed", "REJECTED", null, 3);
        jdbc.update("UPDATE tool_execution SET duration_ms=0 WHERE task_id=?", task);
        Map<?, ?> values = (Map<?, ?>) new ObservationMetricRepository(jdbc).overview(admin, RANGE).get("metrics");
        assertThat(values.get("M10")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
            .containsEntry("value", 1L);
        assertThat(values.get("M11")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
            .containsEntry("sampleCount", 0L).containsEntry("value", null).containsEntry("state", "NO_DATA");
        assertThat(items(Map.of("items", values.get("toolRanking"))).get(0)).containsEntry("averageMs", null);
    }

    /** 全拒绝批次保留规划、全部终态和回填事实，不虚构执行开始或误标记录缺口。 */
    @Test
    void allRejectedBatchHasNoExecutionStartAndNoFalseMissingFields() {
        String task = task("all-rejected", TENANT, 0, 10);
        model(task, 1, "SUCCEEDED", 1, 2);
        tool(task, "denied", "REJECTED", null, 4);
        batch(task);
        jdbc.update("UPDATE tool_batch_observation SET started_at=NULL,all_terminal_at=?,"
            + "results_appended_at=?,completed_at=?,duration_ms=1000 WHERE task_id=?", at(4), at(5), at(5), task);
        Map<String, Object> timeline = tasks.timeline(admin, task, Map.of());
        Map<String, Object> batch = node(items(timeline), "batch:1");
        assertThat(batch).containsEntry("startedAt", null).containsEntry("status", "APPENDED");
        assertThat(batch.get("missingFields")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
            .isEmpty();
        assertThat(node(items(timeline), "tool:denied")).containsEntry("durationMs", null);
        assertThat(timeline).containsEntry("state", "OK");
    }

    /** JSON元数据时间和顶层端点表示同一UTC绝对时刻，保留微秒且不把NULL格式化成文本。 */
    @Test
    void batchDetailsUseExplicitUtcTimesAndPreserveNulls() {
        String task = task("utc-details", TENANT, 0, 20);
        model(task, 1, "SUCCEEDED", 1, 2);
        batch(task);
        Instant planned = FROM.plusSeconds(3).plusNanos(123456000);
        Instant terminal = FROM.plusSeconds(8).plusNanos(654321000);
        Instant appended = FROM.plusSeconds(9).plusNanos(111222000);
        jdbc.update("UPDATE tool_batch_observation SET planned_at=?,all_terminal_at=?,results_appended_at=? "
            + "WHERE task_id=?", Timestamp.from(planned), Timestamp.from(terminal), Timestamp.from(appended), task);
        List<Map<String, Object>> nodes = items(tasks.timeline(admin, task, Map.of()));
        Map<String, Object> batch = node(nodes, "batch:1");
        tools.jackson.databind.JsonNode details = (tools.jackson.databind.JsonNode) batch.get("details");
        assertThat(details.path("plannedAt").asText()).isEqualTo(planned.toString());
        assertThat(details.path("allTerminalAt").asText()).isEqualTo(terminal.toString());
        assertThat(details.path("resultsAppendedAt").asText()).isEqualTo(appended.toString());
        assertThat(Instant.parse(details.path("allTerminalAt").asText()))
            .isEqualTo(Instant.parse(batch.get("completedAt").toString()));
        assertThat(Instant.parse(details.path("resultsAppendedAt").asText()))
            .isEqualTo(Instant.parse(node(nodes, "append:1").get("startedAt").toString()));
        jdbc.update("UPDATE tool_batch_observation SET planned_at=NULL,all_terminal_at=NULL,"
            + "results_appended_at=NULL WHERE task_id=?", task);
        tools.jackson.databind.JsonNode missing = (tools.jackson.databind.JsonNode)
            node(items(tasks.timeline(admin, task, Map.of())), "batch:1").get("details");
        assertThat(missing.path("plannedAt").isNull()).isTrue();
        assertThat(missing.path("allTerminalAt").isNull()).isTrue();
        assertThat(missing.path("resultsAppendedAt").isNull()).isTrue();
    }

    /** 任务终态与阶段RUNNING矛盾时只投影UNKNOWN，迟到的真实终态可自然恢复。 */
    @Test
    void unfinishedStageAfterTaskTerminalIsUnknownUntilRealResultArrives() {
        for (String terminal : List.of("COMPLETED", "FAILED", "CANCELLED", "INTERRUPTED")) {
            String task = task("unfinished-" + terminal, TENANT, 0, null);
            jdbc.update("INSERT INTO task_stage_observation(tenant_id,task_id,node_id,stage_type,status,"
                + "created_at,started_at) VALUES(?,?,?,'CONTEXT_PREPARE','RUNNING',?,?)",
                TENANT, task, task, at(2), at(2));
            String nodeId = "stage:" + task;
            Map<String, Object> active = node(items(tasks.timeline(admin, task, Map.of())), nodeId);
            assertThat(active).containsEntry("status", "RUNNING").containsEntry("completedAt", null);
            assertThat(active.get("missingFields")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                .doesNotContain("completedAt");
            jdbc.update("UPDATE agent_task SET status=?,completed_at=? WHERE id=?", terminal, at(10), task);
            Map<String, Object> timeline = tasks.timeline(admin, task, Map.of());
            Map<String, Object> unknown = node(items(timeline), nodeId);
            assertThat(unknown).containsEntry("status", "UNKNOWN").containsEntry("completedAt", null)
                .containsEntry("startedAt", FROM.plusSeconds(2).toString())
                .containsEntry("errorClass", "STAGE_RESULT_UNKNOWN");
            assertThat(unknown.get("missingFields")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                .contains("completedAt");
            tools.jackson.databind.JsonNode details = (tools.jackson.databind.JsonNode) unknown.get("details");
            assertThat(details.path("recordedStatus").asText()).isEqualTo("RUNNING");
            assertThat(details.path("taskStatus").asText()).isEqualTo(terminal);
            assertThat(timeline).containsEntry("state", "PARTIAL");
            assertThat(jdbc.queryForObject("SELECT status FROM task_stage_observation WHERE task_id=?",
                String.class, task)).isEqualTo("RUNNING");
            jdbc.update("UPDATE task_stage_observation SET status='SUCCEEDED',completed_at=?,duration_ms=4000 "
                + "WHERE task_id=?", at(6), task);
            Map<String, Object> recovered = tasks.timeline(admin, task, Map.of());
            assertThat(node(items(recovered), nodeId)).containsEntry("status", "SUCCEEDED")
                .containsEntry("completedAt", FROM.plusSeconds(6).toString()).containsEntry("errorClass", null);
            assertThat(recovered).containsEntry("state", "OK");
        }
    }

    /** 任务构造仅包含隔离测试事实，敏感正文用于验证查询白名单。 */
    private String task(String name, String tenant, int start, Integer end) {
        String id = UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)).toString();
        jdbc.update("INSERT INTO conversation(id,tenant_id,user_id,title,status,created_at,updated_at) "
            + "VALUES(?,?,'tester','测试会话','ACTIVE',?,?)", id, tenant, at(start), at(start));
        jdbc.update("INSERT INTO agent_task(id,conversation_id,tenant_id,user_id,user_message_id,assistant_message_id,"
            + "status,system_prompt_hash,system_prompt_content,heartbeat_deadline_at,started_at,completed_at,"
            + "updated_at,mode_snapshot) VALUES(?,?,?,'tester',1,2,?,'test-hash','secret-prompt',?,?,?,?,'PROBLEM')",
            id, id, tenant, end == null ? "RUNNING" : "COMPLETED", at(start + 300), at(start), at(end), at(start));
        return id;
    }

    /** 模型有真实轮次、供应商用量及端点。 */
    private void model(String task, int round, String status, int start, int end) {
        String call = UUID.nameUUIDFromBytes((task + round).getBytes(StandardCharsets.UTF_8)).toString();
        jdbc.update("INSERT INTO model_call_observation(call_id,tenant_id,task_id,model_round,purpose,status,"
            + "usage_source,prompt_tokens,completion_tokens,total_tokens,started_at,completed_at,updated_at) "
            + "VALUES(?,?,?,?,'MAIN_LOOP',?,'PROVIDER',10,5,15,?,?,?)", call, TENANT, task,
            round, status, at(start), at(end), at(end));
    }

    /** 工具固定归第一轮，拒绝状态允许没有实际开始。 */
    private void tool(String task, String call, String status, Integer start, int end) {
        jdbc.update("INSERT INTO tool_execution(task_id,tool_call_id,idempotency_key,tool_name,status,batch_no,"
            + "arguments_json,duration_ms,created_at,started_at,completed_at,updated_at) "
            + "VALUES(?,?,?,'test_tool',?,1,'secret-args',3000,?,?,?,?)", task, call,
            ObservationCrypto.hash(task + call), status, at(start == null ? end : start), at(start), at(end), at(end));
    }

    /** 完整回填端点独立保存，批次耗时采用真实墙钟值。 */
    private void batch(String task) {
        jdbc.update("INSERT INTO tool_batch_observation(tenant_id,task_id,batch_no,planned_count,terminal_count,"
            + "barrier_status,planned_at,started_at,all_terminal_at,results_appended_at,completed_at,duration_ms) "
            + "VALUES(?,?,1,1,1,'APPENDED',?,?,?,?,?,4000)", TENANT, task, at(3), at(4), at(8), at(9), at(9));
    }

    /** 旧阶段故意缺少端点，用于验证历史兼容边界。 */
    private void stage(String task, String status, Integer round) {
        jdbc.update("INSERT INTO task_stage_observation(tenant_id,task_id,stage_type,status,model_round,created_at) "
            + "VALUES(?,?,'CONTEXT_COMPRESS',?,?,?)", TENANT, task, status, round, at(1));
    }

    /** 构造有限、显式的筛选参数。 */
    private Map<String, String> query(String... pairs) {
        Map<String, String> query = new HashMap<>(RANGE);
        for (int index = 0; index < pairs.length; index += 2) {
            query.put(pairs[index], pairs[index + 1]);
        }
        return query;
    }

    /** 保留MySQL返回类型，仅统一列表泛型供断言使用。 */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> items(Map<String, Object> page) {
        return (List<Map<String, Object>>) page.get("items");
    }

    /** 节点按稳定标识查找，不依赖异步记录顺序。 */
    private Map<String, Object> node(List<Map<String, Object>> nodes, String id) {
        return nodes.stream().filter(row -> id.equals(row.get("id"))).findFirst().orElseThrow();
    }

    /** 绝对时刻统一为UTC，不硬编码任何地区时区。 */
    private Timestamp at(Integer offset) {
        return offset == null ? null : Timestamp.from(FROM.plusSeconds(offset));
    }
}
