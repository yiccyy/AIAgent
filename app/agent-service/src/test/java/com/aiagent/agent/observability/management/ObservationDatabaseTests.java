package com.aiagent.agent.observability.management;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.aiagent.agent.config.properties.AppProperties.LlmProperties;
import com.aiagent.agent.config.properties.AppProperties.ModelExecutionProperties;
import com.aiagent.agent.llm.model.ModelCallScope;
import com.aiagent.agent.task.entity.ModelCallUsageEntity;
import com.aiagent.agent.tool.model.PreparedToolExecution;
import com.aiagent.agent.tool.model.ToolCall;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Timestamp;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

/** 使用独立随机端口 MySQL 和真实完整 DDL 对账，不访问运行环境或外部模型。 */
@Testcontainers(disabledWithoutDocker = true)
class ObservationDatabaseTests {
    private static final String TENANT = "observation-test-a";
    private static final String OTHER_TENANT = "observation-test-b";
    private static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant TO = FROM.plusSeconds(86400);
    private static final Map<String, String> RANGE = Map.of("from", FROM.toString(), "to", TO.toString());
    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.0")
        .withDatabaseName("observation_regression").withUsername("observation_test")
        .withPassword(UUID.randomUUID().toString()).withInitScript("db/agent-service-schema.sql");
    @TempDir
    Path directory;
    private JdbcTemplate jdbc;
    private ObservationMetricRepository metrics;
    private RuntimeObservationRecorder recorder;
    private ObservationQueryExecutor executor;
    private SimpleMeterRegistry registry;
    private final ObservationAdmin admin = new ObservationAdmin(1, "test-observer", TENANT, "test-token-hash");

    @BeforeEach
    void initializeIsolatedDatabase() {
        String url = MYSQL.getJdbcUrl();
        url += url.contains("?") ? "&serverTimezone=UTC" : "?serverTimezone=UTC";
        DriverManagerDataSource source = new DriverManagerDataSource(url, MYSQL.getUsername(), MYSQL.getPassword());
        jdbc = new JdbcTemplate(source);
        clearFixture();
        ObservationProperties properties = new ObservationProperties();
        properties.setQueryWorkers(1);
        properties.setWriteWorkers(1);
        properties.setWriteQueueCapacity(128);
        properties.setWriteMaxQueueWait(Duration.ofSeconds(10));
        registry = new SimpleMeterRegistry();
        executor = new ObservationQueryExecutor(properties, registry);
        recorder = new RuntimeObservationRecorder(jdbc, executor, new LlmProperties(), registry);
        recorder.setExecutionProperties(new ModelExecutionProperties());
        recorder.setPrices(new ObservationPriceService(jdbc, new DataSourceTransactionManager(source)));
        metrics = new ObservationMetricRepository(jdbc);
    }

    @AfterEach
    void releaseOnlyTestResources() {
        executor.close();
        registry.close();
    }

    /** 工具审计不进入Redis Outbox，不能因默认PENDING造成永久积压告警。 */
    @Test
    void pendingDispatchCountsOnlyTaskOutboxEvents() {
        String task = task("event-scope", TENANT, null, "KNOWLEDGE", null, FROM, FROM.plusSeconds(10));
        jdbc.update("INSERT INTO agent_event(task_id,event_sequence,event_type,event_source,created_at) "
            + "VALUES(?,1,'TOOL_STARTED','HARNESS',?)", task, ts(FROM));
        jdbc.update("INSERT INTO agent_event(task_id,event_sequence,event_type,event_source,created_at) "
            + "VALUES(?,2,'TASK_EVENT','HARNESS',?)", task, ts(FROM));
        assertThat(metric("M14")).containsEntry("value", 1L);
        jdbc.update("UPDATE agent_event SET publish_status='PUBLISHED',published_at=? "
            + "WHERE task_id=? AND event_type='TASK_EVENT'", ts(FROM.plusSeconds(2)), task);
        assertThat(metric("M14")).containsEntry("value", 0L);
        assertThat(jdbc.queryForObject("SELECT publish_status FROM agent_event "
            + "WHERE task_id=? AND event_type='TOOL_STARTED'", String.class, task)).isEqualTo("PENDING");
    }

    @Test
    void problemRateUsesDistinctTerminalCohortAndFirstRealResolution() {
        task("a-1", TENANT, "problem-a", "PROBLEM", "RESOLVED", FROM.plusSeconds(1), FROM.plusSeconds(10));
        task("a-2", TENANT, "problem-a", "PROBLEM", "CONTINUE", FROM.plusSeconds(2), FROM.plusSeconds(20));
        task("b", TENANT, "problem-b", "PROBLEM", "UNABLE_TO_CONFIRM", FROM.plusSeconds(3), FROM.plusSeconds(30));
        task("history", TENANT, "problem-old", "PROBLEM", "RESOLVED", FROM, FROM.plusSeconds(40));
        task("foreign", OTHER_TENANT, "problem-foreign", "PROBLEM", "RESOLVED", FROM, FROM.plusSeconds(50));
        transition("problem-a", null, "OPEN", FROM.minusSeconds(10));
        transition("problem-a", "OPEN", "RESOLVED", FROM.plusSeconds(10));
        transition("problem-b", null, "OPEN", FROM.minusSeconds(10));
        transition("problem-old", null, "OPEN", FROM.minusSeconds(30));
        transition("problem-old", "OPEN", "RESOLVED", FROM.minusSeconds(20));
        transition("problem-old", "OPEN", "RESOLVED", FROM.plusSeconds(40));
        transition("outside-cohort", null, "OPEN", FROM);
        transition("outside-cohort", "OPEN", "RESOLVED", FROM.plusSeconds(10));

        Map<String, Object> value = metric("M04");
        assertThat(value).containsEntry("numerator", 1L).containsEntry("denominator", 3L);
        assertThat(value).containsEntry("sampleCount", 3L).containsEntry("missingCount", 0L);
        assertThat(value).containsEntry("state", "OK");
    }

    @Test
    void modelDeclaredResolutionUsesKnownOutcomesAndKeepsMissingSeparate() {
        task("resolved", TENANT, "one-problem", "PROBLEM", "RESOLVED", FROM, FROM.plusSeconds(1));
        task("continued", TENANT, "one-problem", "PROBLEM", "CONTINUE", FROM, FROM.plusSeconds(2));
        task("unknown", TENANT, "missing-problem", "PROBLEM", null, FROM, FROM.plusSeconds(3));
        task("knowledge", TENANT, null, "KNOWLEDGE", "RESOLVED", FROM, FROM.plusSeconds(4));
        task("not-finished", TENANT, "running-problem", "PROBLEM", "RESOLVED", FROM, null);
        task("right-boundary", TENANT, "later-problem", "PROBLEM", "RESOLVED", FROM, TO);

        assertThat(metric("M05")).containsEntry("numerator", 1L).containsEntry("denominator", 2L)
            .containsEntry("missingCount", 1L).containsEntry("state", "PARTIAL");
        assertThat(metric("M04")).containsEntry("denominator", 2L).containsEntry("missingCount", 2L)
            .containsEntry("state", "NOT_COLLECTED").containsEntry("value", null);
        Map<String, Object> view = metrics.overview(admin, Map.of("from", FROM.toString(), "to", TO.toString(),
            "mode", "KNOWLEDGE"));
        assertThat(metric(view, "M04")).containsEntry("state", "NOT_APPLICABLE");
        assertThat(metric(view, "M05")).containsEntry("state", "NOT_APPLICABLE");
    }

    @Test
    void modelAndToolWindowsUseCompletionAndExcludeRightBoundary() {
        String task = task("window", TENANT, null, "PROBLEM", "CONTINUE", FROM.minusSeconds(60), TO);
        model(task, TENANT, "before-start", FROM.minusSeconds(60), FROM, 25L, "MAIN_LOOP");
        model(task, TENANT, "inside", FROM.plusSeconds(1), TO.minusNanos(1000), 100L, "MAIN_LOOP");
        model(task, TENANT, "at-end", FROM, TO, 900L, "MAIN_LOOP");
        model(task, TENANT, "after-end", FROM.plusSeconds(5), TO.plusSeconds(5), 900L, "MAIN_LOOP");
        model(task, TENANT, "still-running", FROM, null, null, "MAIN_LOOP");
        model(task, TENANT, "eval", FROM, FROM.plusSeconds(5), 900L, "EVALUATION");
        model(task, OTHER_TENANT, "foreign", FROM, FROM.plusSeconds(5), 900L, "MAIN_LOOP");
        tool(task, "before-start", FROM.minusSeconds(60), FROM, 25L);
        tool(task, "inside", FROM.plusSeconds(1), TO.minusNanos(1000), 100L);
        tool(task, "at-end", FROM, TO, 900L);
        tool(task, "after-end", FROM, TO.plusSeconds(5), 900L);
        tool(task, "still-running", FROM, null, null);

        Map<String, Object> view = metrics.overview(admin, RANGE);
        assertThat(metric(view, "M08")).containsEntry("sampleCount", 2L).containsEntry("p95", 100L);
        assertThat(metric(view, "M10")).containsEntry("value", 2L);
        assertThat(metric(view, "M11")).containsEntry("sampleCount", 2L).containsEntry("p95", 100L);
    }

    @Test
    void durationHistogramKeepsMissingAndOverflowSeparateFromFiniteBuckets() {
        String task = task("histogram", TENANT, null, "PROBLEM", "CONTINUE", FROM, FROM.plusSeconds(10));
        List<Long> values = java.util.Arrays.asList(10L, 80L, 240L, 700L, null, -1L);
        for (int index = 0; index < values.size(); index++) {
            model(task, TENANT, "sample-" + index, FROM, FROM.plusSeconds(index + 1), values.get(index), "MAIN_LOOP");
        }
        Map<String, Object> finite = metric("M08");
        assertThat(finite).containsEntry("sampleCount", 4L).containsEntry("missingCount", 2L);
        assertThat(finite).containsEntry("p50", 100L).containsEntry("p95", 1000L)
            .containsEntry("method", "HISTOGRAM").containsEntry("state", "PARTIAL");
        model(task, TENANT, "overflow", FROM, FROM.plusSeconds(10), 1_000_000L, "MAIN_LOOP");
        Map<String, Object> overflow = metric("M08");
        assertThat(overflow).containsEntry("sampleCount", 5L).containsEntry("missingCount", 2L)
            .containsEntry("p95", null).containsEntry("value", null).containsEntry("state", "PARTIAL");
    }

    @Test
    void compressionDistinguishesNoSamplesExplicitNotApplicableAndMissingDuration() {
        String task = task("stage", TENANT, null, "PROBLEM", "CONTINUE", FROM, FROM.plusSeconds(10));
        assertThat(metric("M12")).containsEntry("state", "NO_DATA").containsEntry("value", null);
        stage(task, "KNOWLEDGE_SEARCH", "SUCCEEDED", 30L);
        assertThat(metric("M12").get("state")).isNotEqualTo("NOT_APPLICABLE");
        stage(task, "CONTEXT_COMPRESS", "NOT_APPLICABLE", 0L);
        assertThat(metric("M12")).containsEntry("state", "NOT_APPLICABLE").containsEntry("value", null);
        stage(task, "CONTEXT_COMPRESS", "SUCCEEDED", null);
        Map<String, Object> missing = metric("M12");
        assertThat(missing).containsEntry("sampleCount", 0L).containsEntry("missingCount", 1L)
            .containsEntry("value", null).containsEntry("state", "PARTIAL");
    }

    @Test
    void auxiliaryMetadataUsesTrustedScopeAndFinalProviderUsageExactlyOnce() throws Exception {
        String task = task("auxiliary", TENANT, null, "PROBLEM", "CONTINUE", FROM, FROM.plusSeconds(10));
        String conversation = conversationFor(task);
        ObservedModelCall title = new ObservedModelCall(new ModelCallScope(TENANT, conversation, null, null,
            "CONVERSATION_TITLE"), "test-small-model", ObservationCrypto.hash("测试提示词"), null);
        ChatResponse response = response(13, 7, 20);
        AtomicInteger calls = new AtomicInteger();
        assertThat(recorder.invoke(title, () -> {
            calls.incrementAndGet();
            return response;
        })).isSameAs(response);
        drain();
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM model_call_observation WHERE call_id=?",
            title.getId());
        assertThat(row).containsEntry("tenant_id", TENANT).containsEntry("conversation_id", conversation)
            .containsEntry("purpose", "CONVERSATION_TITLE").containsEntry("task_id", null)
            .containsEntry("model_round", null).containsEntry("model", "test-small-model")
            .containsEntry("usage_source", "PROVIDER").containsEntry("prompt_tokens", 13)
            .containsEntry("completion_tokens", 7).containsEntry("total_tokens", 20)
            .containsEntry("status", "SUCCEEDED");
        assertThat(row.get("prompt_hash")).isEqualTo(ObservationCrypto.hash("测试提示词"));
        assertThat(row.get("prompt_hash")).isNotEqualTo("测试提示词");
        recorder.cancel(title);
        drain();
        assertThat(calls.get()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_call_observation", Integer.class)).isEqualTo(1);
        assertThat(recorder.writeFailures()).isZero();
    }

    @Test
    void wrongTenantObservationCannotChangeSuccessfulSupplierResult() throws Exception {
        String task = task("scope-mismatch", TENANT, null, "PROBLEM", null, FROM, null);
        ObservedModelCall call = new ObservedModelCall(new ModelCallScope(OTHER_TENANT, conversationFor(task),
            null, null, "CONVERSATION_TITLE"), "test-model", null, null);
        ChatResponse response = response(1, 1, 2);
        assertThatCode(() -> recorder.invoke(call, () -> response)).doesNotThrowAnyException();
        drain();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_call_observation", Integer.class)).isZero();
        assertThat(recorder.writeFailures()).isEqualTo(2);
    }

    @Test
    void problemSummaryResolvesTrustedMetadataAndKeepsMissingUsageUnknown() throws Exception {
        String task = task("summary-source", TENANT, null, "PROBLEM", null, FROM, null);
        String problem = id("summary-problem");
        jdbc.update("INSERT INTO problem(id,conversation_id,tenant_id,user_id,title,status,current_stage,"
            + "timezone,created_at,updated_at) VALUES(?,?,?,'test-user','测试问题','OPEN','INIT',?,?,?)",
            problem, conversationFor(task), TENANT, java.time.ZoneId.systemDefault().getId(), ts(FROM), ts(FROM));
        ObservedModelCall call = new ObservedModelCall(ModelCallScope.summaryProblem(problem),
            "summary-test-model", null, null);
        ChatResponse response = mock(ChatResponse.class);
        when(response.getMetadata()).thenReturn(null);
        recorder.invoke(call, () -> response);
        drain();
        assertThat(jdbc.queryForMap("SELECT tenant_id,conversation_id,task_id,purpose,model_round,usage_source,"
            + "prompt_tokens,completion_tokens FROM model_call_observation WHERE call_id=?", call.getId()))
            .containsEntry("tenant_id", TENANT).containsEntry("conversation_id", conversationFor(task))
            .containsEntry("task_id", null).containsEntry("purpose", "CONTEXT_SUMMARY")
            .containsEntry("model_round", null).containsEntry("usage_source", "UNAVAILABLE")
            .containsEntry("prompt_tokens", null).containsEntry("completion_tokens", null);
        assertThat(recorder.writeFailures()).isZero();
    }

    @Test
    void supplierFailureRemainsBusinessFailureWithOnlyFiniteObservationError() throws Exception {
        ObservedModelCall call = new ObservedModelCall(new ModelCallScope(TENANT, null, null, null,
            "EVALUATION"), "test-model", null, null);
        IllegalStateException failure = new IllegalStateException("不可写入观测的测试正文");
        assertThatThrownBy(() -> recorder.invoke(call, () -> {
            throw failure;
        })).isSameAs(failure);
        drain();
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM model_call_observation WHERE call_id=?",
            call.getId());
        assertThat(row).containsEntry("status", "FAILED").containsEntry("error_class", "MODEL_ERROR")
            .containsEntry("usage_source", "UNAVAILABLE").containsEntry("total_tokens", null);
        assertThat(row.toString()).doesNotContain(failure.getMessage());
        assertThat(recorder.writeFailures()).isZero();
    }

    @Test
    void preStartCancellationNeverCallsSupplierOrCreatesModelSample() throws Exception {
        ObservedModelCall call = new ObservedModelCall(new ModelCallScope(TENANT, null, null, null,
            "EVALUATION"), "test-model", null, null);
        AtomicInteger calls = new AtomicInteger();
        recorder.cancel(call);
        assertThatThrownBy(() -> recorder.invoke(call, () -> {
            calls.incrementAndGet();
            return response(1, 1, 2);
        })).isInstanceOf(java.util.concurrent.CancellationException.class);
        drain();
        assertThat(calls.get()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_call_observation", Integer.class)).isZero();
    }

    @Test
    void confirmedMainResultSurvivesLateStartAndCancelWithoutDuplicateUsage() throws Exception {
        String task = task("main", TENANT, null, "PROBLEM", "CONTINUE", FROM, FROM.plusSeconds(10));
        ModelCallUsageEntity usage = new ModelCallUsageEntity();
        usage.setTaskId(task);
        usage.setModelRequestNumber(1);
        usage.setStatus("SUCCEEDED");
        usage.setStartedAt(FROM);
        usage.setDurationMs(123L);
        usage.setPromptTokens(9);
        usage.setCompletionTokens(4);
        usage.setTotalTokens(13);
        recorder.finishMain(usage);
        recorder.startMain(task, 1);
        recorder.cancelMain(task, 1);
        recorder.finishMain(usage);
        drain();
        assertThat(jdbc.queryForMap("SELECT status,total_tokens,error_class FROM model_call_observation "
            + "WHERE task_id=?", task)).containsEntry("status", "SUCCEEDED").containsEntry("total_tokens", 13)
            .containsEntry("error_class", null);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_call_observation", Integer.class)).isEqualTo(1);
        assertThat(recorder.writeFailures()).isZero();
    }

    @Test
    void staleRunningCallsBecomeUnknownWithoutTouchingActiveOrConfirmedCalls() throws Exception {
        Instant now = Instant.now();
        String ended = task("ended", TENANT, null, "PROBLEM", "CONTINUE", now.minusSeconds(600),
            now.minusSeconds(40));
        String active = task("active", TENANT, null, "PROBLEM", null, now.minusSeconds(600), null);
        String recent = task("recent", TENANT, null, "PROBLEM", "CONTINUE", now.minusSeconds(60),
            now.minusSeconds(5));
        model(ended, TENANT, "ended-call", now.minusSeconds(600), null, null, "MAIN_LOOP");
        model(active, TENANT, "active-call", now.minusSeconds(600), null, null, "MAIN_LOOP");
        model(recent, TENANT, "recent-call", now.minusSeconds(60), null, null, "MAIN_LOOP");
        model(null, TENANT, "old-aux", now.minusSeconds(600), null, null, "CONVERSATION_TITLE");
        model(null, TENANT, "new-aux", now.minusSeconds(5), null, null, "CONTEXT_SUMMARY");
        model(ended, TENANT, "confirmed", now.minusSeconds(600), now.minusSeconds(50), 30L, "MAIN_LOOP");
        recorder.recoverUnknownCalls();
        drain();
        assertStatus("ended-call", "UNKNOWN");
        assertStatus("old-aux", "UNKNOWN");
        assertStatus("active-call", "RUNNING");
        assertStatus("recent-call", "RUNNING");
        assertStatus("new-aux", "RUNNING");
        assertStatus("confirmed", "SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_call_observation", Integer.class)).isEqualTo(6);
        assertThat(recorder.writeFailures()).isZero();
    }

    @Test
    void firstAnswerIsImmutableAndStagesKeepTrustedTaskTenant() throws Exception {
        String task = task("first-answer", TENANT, null, "PROBLEM", "CONTINUE", FROM, FROM.plusSeconds(10));
        recorder.firstAnswer(task, 125);
        recorder.firstAnswer(task, 999);
        recorder.context(task, "NOT_APPLICABLE", 0, 100, 100, 1000);
        recorder.context(task, "SUCCEEDED", 20, 1500, 500, 1000);
        recorder.batch(task, 1, 2, Instant.now().minusMillis(20), 20, true);
        drain();
        assertThat(jdbc.queryForMap("SELECT tenant_id,first_answer_ms FROM task_observation WHERE task_id=?", task))
            .containsEntry("tenant_id", TENANT).containsEntry("first_answer_ms", 125L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_stage_observation WHERE tenant_id=?", Integer.class,
            TENANT)).isEqualTo(2);
        assertThat(jdbc.queryForMap("SELECT barrier_status,planned_count FROM tool_batch_observation WHERE task_id=?",
            task)).containsEntry("barrier_status", "APPENDED").containsEntry("planned_count", 2);
        assertThat(recorder.writeFailures()).isZero();
    }

    @Test
    void mysqlDatetimeRoundTripsAcrossAuthenticatedCursorPages() throws Exception {
        String firstTask = task("page-one", TENANT, null, "PROBLEM", "CONTINUE", FROM.plusSeconds(1),
            FROM.plusSeconds(10));
        String secondTask = task("page-two", TENANT, null, "PROBLEM", "CONTINUE", FROM.plusSeconds(2),
            FROM.plusSeconds(10));
        model(secondTask, TENANT, "page-main", FROM, FROM.plusSeconds(10), 100L, "MAIN_LOOP");
        model(secondTask, TENANT, "page-summary", FROM, FROM.plusSeconds(10), 20L, "CONTEXT_SUMMARY");
        Path key = directory.resolve("cursor-key");
        Files.writeString(key, ObservationCrypto.token());
        ObservationProperties properties = new ObservationProperties();
        properties.setCursorKeyFile(key.toString());
        ObservationTaskRepository repository = new ObservationTaskRepository(jdbc, new ObservationCursor(properties));
        Map<String, String> input = new java.util.HashMap<>(RANGE);
        input.put("size", "1");
        Map<String, Object> first = repository.tasks(admin, input);
        assertThat(first.get("nextCursor")).isInstanceOf(String.class);
        assertThat(firstItem(first)).containsEntry("id", secondTask);
        assertThat(firstItem(first)).containsEntry("startedAt", FROM.plusSeconds(2).toString())
            .containsEntry("modelRequestCount", 1L);
        input.put("cursor", first.get("nextCursor").toString());
        Map<String, Object> second = repository.tasks(admin, input);
        assertThat(firstItem(second)).containsEntry("id", firstTask);
        assertThat(second.get("nextCursor")).isNull();
        assertThat(second.get("snapshotAt")).isEqualTo(first.get("snapshotAt"));
    }

    @Test
    void toolPlanMembersQueueAndBarrierUseRealPersistedEndpoints() throws Exception {
        String task = task("tool-plan", TENANT, null, "PROBLEM", null, FROM, null);
        pendingTool(task, "first");
        pendingTool(task, "second");
        ToolObservationRecorder tools = toolRecorder();
        transactions().executeWithoutResult(status -> tools.planInTransaction(task, 1, FROM.plusSeconds(1),
            List.of(toolPlan("first"), toolPlan("second"))));
        assertThat(batch(task)).containsEntry("barrier_status", "PLANNED").containsEntry("terminal_count", 0)
            .containsEntry("started_at", null).containsEntry("all_terminal_at", null);
        assertThat(jdbc.queryForMap("SELECT batch_no,call_index,queue_ms FROM tool_execution "
            + "WHERE task_id=? AND tool_call_id='second'", task)).containsEntry("batch_no", 1)
            .containsEntry("call_index", 1).containsEntry("queue_ms", null);
        tools.queued(task, "first", TimeUnit.MILLISECONDS.toNanos(12));
        tools.queued(task, "first", TimeUnit.MILLISECONDS.toNanos(99));
        commitTool(tools, task, "first", "RUNNING", FROM.plusSeconds(2), null);
        commitTool(tools, task, "first", "SUCCEEDED", null, FROM.plusSeconds(5));
        drain();
        tools.appended(task, 1);
        drain();
        assertThat(batch(task)).containsEntry("terminal_count", 1).containsEntry("all_terminal_at", null)
            .containsEntry("results_appended_at", null);
        commitTool(tools, task, "second", "REJECTED", null, FROM.plusSeconds(3));
        tools.appended(task, 1);
        tools.stopped(task, 1);
        drain();
        Map<String, Object> batch = batch(task);
        assertThat(batch).containsEntry("barrier_status", "APPENDED").containsEntry("terminal_count", 2);
        assertThat(instant(batch.get("started_at"))).isEqualTo(FROM.plusSeconds(2));
        assertThat(instant(batch.get("all_terminal_at"))).isEqualTo(FROM.plusSeconds(5));
        assertThat(instant(batch.get("results_appended_at"))).isEqualTo(FROM.plusSeconds(7));
        assertThat(((Number) batch.get("duration_ms")).longValue()).isEqualTo(3000);
        assertThat(jdbc.queryForObject("SELECT queue_ms FROM tool_execution WHERE task_id=? AND tool_call_id='first'",
            Long.class, task)).isEqualTo(12L);
        assertThat(recorder.writeFailures()).isZero();
    }

    @Test
    void missingDurableMemberRollsBackWholeBatchPlanAndAssociations() {
        String task = task("invalid-plan", TENANT, null, "PROBLEM", null, FROM, null);
        pendingTool(task, "exists");
        ToolObservationRecorder tools = toolRecorder();
        assertThatThrownBy(() -> transactions().executeWithoutResult(status -> tools.planInTransaction(task, 1,
            FROM.plusSeconds(1), List.of(toolPlan("exists"), toolPlan("missing")))))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("尚未持久化");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tool_batch_observation", Integer.class)).isZero();
        assertThat(jdbc.queryForMap("SELECT batch_no,call_index FROM tool_execution WHERE task_id=?", task))
            .containsEntry("batch_no", null).containsEntry("call_index", null);
    }

    @Test
    void rolledBackRunningTransitionCannotCreateBatchStartEndpoint() throws Exception {
        String task = task("rolled-back-start", TENANT, null, "PROBLEM", null, FROM, null);
        pendingTool(task, "first");
        ToolObservationRecorder tools = toolRecorder();
        transactions().executeWithoutResult(status -> tools.planInTransaction(task, 1, FROM.plusSeconds(1),
            List.of(toolPlan("first"))));
        transactions().executeWithoutResult(status -> {
            jdbc.update("UPDATE tool_execution SET status='RUNNING',started_at=? WHERE task_id=?",
                ts(FROM.plusSeconds(2)), task);
            tools.runningInTransaction(task, "first", FROM.plusSeconds(2));
            status.setRollbackOnly();
        });
        drain();
        assertThat(batch(task)).containsEntry("started_at", null).containsEntry("barrier_status", "PLANNED");
        assertThat(jdbc.queryForObject("SELECT status FROM tool_execution WHERE task_id=?", String.class, task))
            .isEqualTo("PENDING");
    }

    @Test
    void interruptedBatchRecoversKnownTerminalsWithoutClaimingResultsAppended() throws Exception {
        String task = task("lost-batch", TENANT, null, "PROBLEM", null, FROM, null);
        pendingTool(task, "first");
        ToolObservationRecorder tools = toolRecorder();
        transactions().executeWithoutResult(status -> tools.planInTransaction(task, 1, FROM.plusSeconds(1),
            List.of(toolPlan("first"))));
        // 模拟状态已提交但进程在提交回调前退出，恢复只能读取数据库事实，不能重放调用。
        jdbc.update("UPDATE tool_execution SET status='UNKNOWN',started_at=?,completed_at=? WHERE task_id=?",
            ts(FROM.plusSeconds(2)), ts(FROM.plusSeconds(5)), task);
        jdbc.update("UPDATE agent_task SET status='INTERRUPTED',completed_at=? WHERE id=?",
            ts(FROM.plusSeconds(6)), task);
        tools.recoverStoppedBatches();
        drain();
        Map<String, Object> batch = batch(task);
        assertThat(batch).containsEntry("barrier_status", "STOPPED").containsEntry("terminal_count", 1)
            .containsEntry("results_appended_at", null);
        assertThat(instant(batch.get("started_at"))).isEqualTo(FROM.plusSeconds(2));
        assertThat(instant(batch.get("all_terminal_at"))).isEqualTo(FROM.plusSeconds(5));
        assertThat(jdbc.queryForObject("SELECT status FROM tool_execution WHERE task_id=?", String.class, task))
            .isEqualTo("UNKNOWN");
        assertThat(recorder.writeFailures()).isZero();
    }

    /** 所有清理只作用于此测试容器，禁止复用用户运行中的数据源。 */
    /** 真实确认可补齐取消后的 UNKNOWN，标题模式来自可信会话而非缺失的 taskId。 */
    @Test
    void metadataSnapshotKeepsConversationModeAndLateConfirmedProviderResult() throws Exception {
        String task = task("metadata", TENANT, null, "KNOWLEDGE", "CONTINUE", FROM, FROM.plusSeconds(10));
        String conversation = conversationFor(task);
        jdbc.update("UPDATE conversation SET mode='KNOWLEDGE' WHERE id=?", conversation);
        var options = org.springframework.ai.openai.OpenAiChatOptions.builder().model("test-title-model")
            .maxTokens(24).build();
        var prompt = new org.springframework.ai.chat.prompt.Prompt("仅在内存计算的测试正文", options);
        ModelObservationMetadata metadata = ModelObservationMetadata.capture(prompt, options, new LlmProperties());
        ObservedModelCall call = new ObservedModelCall(new ModelCallScope(TENANT, conversation, null, null,
            "CONVERSATION_TITLE"), metadata, null);
        ChatResponse supplied = new ChatResponse(List.of(), ChatResponseMetadata.builder()
            .usage(new org.springframework.ai.chat.metadata.DefaultUsage(13, 7))
            .keyValue("model_version", "provider-test-revision").build());
        recorder.invoke(call, () -> {
            recorder.cancel(call);
            return supplied;
        });
        drain();
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM model_call_observation WHERE call_id=?", call.getId());
        assertThat(row).containsEntry("mode_snapshot", "KNOWLEDGE").containsEntry("status", "SUCCEEDED")
            .containsEntry("model_version", "provider-test-revision").containsEntry("error_class", null)
            .containsEntry("prompt_hash", metadata.getPromptHash()).containsEntry("config_hash", metadata.getConfigHash())
            .containsEntry("total_tokens", 20);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_call_observation", Integer.class)).isEqualTo(1);
        assertThat(recorder.writeFailures()).isZero();
    }

    /** 兼容调用不倒推端点，新调用把真实 UTC 端点连同预算一起写入。 */
    @Test
    void stageAndContextKeepExplicitEndpointsAndLegacyNullEndpoints() throws Exception {
        String task = task("stage-endpoints", TENANT, null, "PROBLEM", "CONTINUE", FROM, FROM.plusSeconds(10));
        Instant start = FROM.plusSeconds(1);
        Instant end = start.plusMillis(125);
        recorder.stage(task, "LEGACY_TEST", "SUCCEEDED", 5L);
        recorder.stage(task, "ENDPOINT_TEST", "SUCCEEDED", 125L, start, end);
        recorder.context(task, "SUCCEEDED", 125L, 1000, 400, 800, start, end);
        drain();
        Map<String, Object> old = jdbc.queryForMap("SELECT * FROM task_stage_observation WHERE stage_type='LEGACY_TEST'");
        assertThat(old).containsEntry("started_at", null).containsEntry("completed_at", null);
        for (String type : List.of("ENDPOINT_TEST", "CONTEXT_COMPRESS")) {
            Map<String, Object> row = jdbc.queryForMap("SELECT * FROM task_stage_observation WHERE stage_type=?", type);
            assertThat(instant(row.get("started_at"))).isEqualTo(start);
            assertThat(instant(row.get("completed_at"))).isEqualTo(end);
        }
        assertThat(recorder.writeFailures()).isZero();
    }

    private void clearFixture() {
        for (String table : List.of("model_call_price_snapshot", "model_call_observation", "task_stage_observation",
            "task_observation", "tool_batch_observation", "problem_status_observation", "task_feedback_audit",
            "task_feedback", "evaluation_sample", "evaluation_run", "agent_event", "tool_execution",
            "model_call_usage", "agent_task", "problem", "conversation", "model_price")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    private String task(String name, String tenant, String problem, String mode, String outcome,
        Instant started, Instant completed) {
        String task = id("task-" + name);
        String conversation = id("conversation-" + name);
        jdbc.update("INSERT INTO conversation(id,tenant_id,user_id,title,status,created_at,updated_at) "
            + "VALUES(?,?,'test-user','测试会话','ACTIVE',?,?)", conversation, tenant, ts(started), ts(started));
        jdbc.update("INSERT INTO agent_task(id,conversation_id,tenant_id,user_id,user_message_id,assistant_message_id,"
            + "status,outcome,system_prompt_hash,system_prompt_content,heartbeat_deadline_at,started_at,completed_at,"
            + "updated_at,problem_id,mode_snapshot) VALUES(?,?,?,'test-user',1,2,?,?,?,'测试提示词',?,?,?,?,?,?)",
            task, conversation, tenant, completed == null ? "RUNNING" : "COMPLETED", outcome,
            ObservationCrypto.hash("测试提示词"), ts(started.plusSeconds(30)), ts(started), ts(completed),
            ts(completed == null ? started : completed), problem == null ? null : id(problem), mode);
        return task;
    }

    private void transition(String problem, String before, String after, Instant at) {
        jdbc.update("INSERT INTO problem_status_observation(tenant_id,problem_id,old_status,new_status,created_at) "
            + "VALUES(?,?,?,?,?)", TENANT, id(problem), before, after, ts(at));
    }

    private void model(String task, String tenant, String name, Instant started, Instant completed,
        Long duration, String purpose) {
        jdbc.update("INSERT INTO model_call_observation(call_id,tenant_id,task_id,purpose,status,usage_source,"
            + "duration_ms,started_at,completed_at,updated_at) VALUES(?,?,?,?,?,'UNAVAILABLE',?,?,?,?)", id(name),
            tenant, task, purpose, completed == null ? "RUNNING" : "SUCCEEDED", duration, ts(started),
            ts(completed), ts(completed == null ? started : completed));
    }

    private void tool(String task, String name, Instant started, Instant completed, Long duration) {
        jdbc.update("INSERT INTO tool_execution(task_id,tool_call_id,idempotency_key,tool_name,status,"
            + "duration_ms,started_at,completed_at,created_at,updated_at) VALUES(?,?,?,'test_tool',?,?,?,?,?,?)",
            task, name, ObservationCrypto.hash(task + name), completed == null ? "RUNNING" : "SUCCEEDED", duration,
            ts(started), ts(completed), ts(started), ts(completed == null ? started : completed));
    }

    private void stage(String task, String type, String status, Long duration) {
        jdbc.update("INSERT INTO task_stage_observation(tenant_id,task_id,stage_type,status,duration_ms,created_at) "
            + "VALUES(?,?,?,?,?,?)", TENANT, task, type, status, duration, ts(FROM.plusSeconds(5)));
    }

    private void pendingTool(String task, String name) {
        tool(task, name, FROM, null, null);
        jdbc.update("UPDATE tool_execution SET status='PENDING',started_at=NULL WHERE task_id=? AND tool_call_id=?",
            task, name);
    }

    private ToolObservationRecorder toolRecorder() {
        return new ToolObservationRecorder(jdbc, executor,
            java.time.Clock.fixed(FROM.plusSeconds(7), java.time.ZoneOffset.UTC));
    }

    private org.springframework.transaction.support.TransactionTemplate transactions() {
        return new org.springframework.transaction.support.TransactionTemplate(
            new DataSourceTransactionManager(jdbc.getDataSource()));
    }

    private PreparedToolExecution toolPlan(String name) {
        return PreparedToolExecution.internal(new ToolCall(name, "function", "test_tool", "{}"), "{}");
    }

    private Map<String, Object> batch(String task) {
        return jdbc.queryForMap("SELECT * FROM tool_batch_observation WHERE task_id=? AND batch_no=1", task);
    }

    private void commitTool(ToolObservationRecorder tools, String task, String call, String status,
        Instant start, Instant end) {
        transactions().executeWithoutResult(transaction -> {
            jdbc.update("UPDATE tool_execution SET status=?,started_at=COALESCE(started_at,?),"
                + "completed_at=? WHERE task_id=? AND tool_call_id=?", status, ts(start), ts(end), task, call);
            if ("RUNNING".equals(status)) {
                tools.runningInTransaction(task, call, start);
            } else {
                tools.terminalInTransaction(task);
            }
        });
    }

    private Instant instant(Object value) {
        return Instant.parse(ObservationViews.row(Map.of("at", value)).get("at").toString());
    }

    private ChatResponse response(int input, int output, int total) {
        Usage usage = mock(Usage.class);
        when(usage.getPromptTokens()).thenReturn(input);
        when(usage.getCompletionTokens()).thenReturn(output);
        when(usage.getTotalTokens()).thenReturn(total);
        return new ChatResponse(List.of(), ChatResponseMetadata.builder().usage(usage).build());
    }

    /** 单写线程的队尾屏障保证所有已提交观测已终态，避免用固定 sleep 猜测写入时机。 */
    private void drain() throws InterruptedException {
        CountDownLatch finished = new CountDownLatch(1);
        executor.observe(finished::countDown);
        assertThat(finished.await(10, TimeUnit.SECONDS)).isTrue();
    }

    private Map<String, Object> metric(String name) {
        return metric(metrics.overview(admin, RANGE), name);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> metric(Map<String, Object> overview, String name) {
        return (Map<String, Object>) ((Map<?, ?>) overview.get("metrics")).get(name);
    }

    private void assertStatus(String name, String expected) {
        assertThat(jdbc.queryForObject("SELECT status FROM model_call_observation WHERE call_id=?", String.class,
            id(name))).isEqualTo(expected);
    }

    private String conversationFor(String task) {
        return jdbc.queryForObject("SELECT conversation_id FROM agent_task WHERE id=?", String.class, task);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> firstItem(Map<String, Object> page) {
        return ((List<Map<String, Object>>) page.get("items")).get(0);
    }

    private String id(String name) {
        return UUID.nameUUIDFromBytes(name.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    private Timestamp ts(Instant time) {
        return time == null ? null : Timestamp.from(time);
    }
}
