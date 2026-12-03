package com.aiagent.agent.observability.management;

import static org.assertj.core.api.Assertions.assertThat;

import com.aiagent.agent.config.properties.AppProperties.LlmProperties;
import com.aiagent.agent.tool.model.ToolErrorType;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.model.ToolResultStatus;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.ObjectMapper;

/** 真实MySQL验证阶段生命周期；可控写入顺序用于复现异步开始晚于终态的竞态。 */
@Testcontainers(disabledWithoutDocker = true)
class ObservationStageDatabaseTests {
    private static final String TENANT = "stage-test";
    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.0")
        .withDatabaseName("stage_regression").withUsername("stage_test")
        .withPassword(UUID.randomUUID().toString()).withInitScript("db/agent-service-schema.sql");
    private JdbcTemplate jdbc;
    private SimpleMeterRegistry registry;
    private ControlledExecutor executor;
    private RuntimeObservationRecorder recorder;
    private String taskId;

    /** 每例创建独立任务，不读取或改写本地运行环境的数据。 */
    @BeforeEach
    void prepareTask() {
        String url = MYSQL.getJdbcUrl();
        url += url.contains("?") ? "&serverTimezone=UTC" : "?serverTimezone=UTC";
        jdbc = new JdbcTemplate(new DriverManagerDataSource(url, MYSQL.getUsername(), MYSQL.getPassword()));
        registry = new SimpleMeterRegistry();
        executor = new ControlledExecutor(registry);
        recorder = new RuntimeObservationRecorder(jdbc, executor, new LlmProperties(), registry);
        taskId = UUID.randomUUID().toString();
        String conversation = UUID.randomUUID().toString();
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("INSERT INTO conversation(id,tenant_id,user_id,title,status,created_at,updated_at) "
            + "VALUES(?,?,'stage-user','阶段测试','ACTIVE',?,?)", conversation, TENANT, now, now);
        jdbc.update("INSERT INTO agent_task(id,conversation_id,tenant_id,user_id,user_message_id,assistant_message_id,"
            + "status,system_prompt_hash,system_prompt_content,heartbeat_deadline_at,"
            + "started_at,updated_at,mode_snapshot) "
            + "VALUES(?,?,?,'stage-user',1,2,'RUNNING',?,'阶段测试',?,?,?,'PROBLEM')", taskId, conversation, TENANT,
            ObservationCrypto.hash("阶段测试"), now, now, now);
    }

    /** 仅关闭本例的观测线程资源。 */
    @AfterEach
    void closeResources() {
        executor.close();
        registry.close();
    }

    /** 进行中节点先可见，完成更新原行且保留显式模型轮次。 */
    @Test
    void runningStageBecomesTerminalWithoutCreatingAnotherNode() {
        ObservedStage stage = recorder.startStage(taskId, "CONTEXT_COMPRESS", 3);
        executor.runFirst();
        Map<String, Object> running = row();
        assertThat(running).containsEntry("status", "RUNNING").containsEntry("model_round", 3)
            .containsEntry("duration_ms", null).containsEntry("completed_at", null);
        assertThat(instant(running.get("started_at"))).isEqualTo(stage.getStartedAt().truncatedTo(ChronoUnit.MICROS));
        recorder.finishContext(stage, "SUCCEEDED", null, 1500, 500, 1000);
        executor.runAll();
        Map<String, Object> completed = row();
        assertThat(completed).containsEntry("id", running.get("id")).containsEntry("status", "SUCCEEDED")
            .containsEntry("token_before", 1500).containsEntry("token_after", 500).containsEntry("token_budget", 1000);
        assertThat(((Number) completed.get("duration_ms")).longValue()).isNotNegative();
        assertThat(completed.get("completed_at")).isNotNull();
        assertThat(nodeCount()).isEqualTo(1);
    }

    /** 终态先插入、开始后到达时，失败、预算和真实结束时间不能倒退。 */
    @Test
    void lateRunningWriteCannotOverwriteConfirmedFailure() {
        ObservedStage stage = recorder.startStage(taskId, "CONTEXT_COMPRESS", 4);
        recorder.finishContext(stage, "FAILED", "CONTEXT_COMPRESSION_FAILED", 1500, null, 1000);
        executor.runLast();
        Map<String, Object> first = row();
        executor.runAll();
        assertThat(row()).containsEntry("status", "FAILED").containsEntry("error_class", "CONTEXT_COMPRESSION_FAILED")
            .containsEntry("completed_at", first.get("completed_at"))
            .containsEntry("duration_ms", first.get("duration_ms"))
            .containsEntry("token_before", 1500).containsEntry("token_after", null);
        assertThat(nodeCount()).isEqualTo(1);
    }

    /** 取消与成功竞争只接受第一个终态，重复收尾不会创建新节点。 */
    @Test
    void cancellationWinsOverRepeatedTerminalNotifications() {
        ObservedStage stage = recorder.startStage(taskId, "CONTEXT_PREPARE", null);
        recorder.finishStage(stage, "CANCELLED", "CANCELLED");
        recorder.finishStage(stage, "SUCCEEDED", null);
        executor.runAll();
        assertThat(row()).containsEntry("status", "CANCELLED").containsEntry("error_class", "CANCELLED")
            .containsEntry("model_round", null).containsEntry("tool_call_id", null);
        assertThat(nodeCount()).isEqualTo(1);
    }

    /** 未压缩保留预算事实，不能产生假的执行区间或零耗时样本。 */
    @Test
    void notAppliedContextHasBudgetButNoExecutionEndpoints() {
        recorder.contextNotApplied(taskId, 5, 100, 1000);
        executor.runAll();
        assertThat(row()).containsEntry("status", "NOT_APPLICABLE").containsEntry("model_round", 5)
            .containsEntry("started_at", null).containsEntry("completed_at", null).containsEntry("duration_ms", null)
            .containsEntry("token_before", 100).containsEntry("token_after", 100);
    }

    /** 检索使用已持久化工具端点、轮次和标识，重复采集仍只有一行。 */
    @Test
    void searchUsesPersistedToolFactsAndStableCallIdentity() {
        Instant start = Instant.parse("2026-01-01T00:00:01Z");
        Instant end = start.plusMillis(37);
        String call = "actual-search-call";
        jdbc.update("INSERT INTO tool_execution(task_id,tool_call_id,idempotency_key,tool_name,status,"
            + "duration_ms,batch_no,started_at,completed_at,created_at,updated_at) "
            + "VALUES(?,?,?,'rag.search_knowledge','SUCCEEDED',37,9,?,?,?,?)", taskId, call,
            ObservationCrypto.hash(taskId + call), Timestamp.from(start), Timestamp.from(end),
            Timestamp.from(start.minusSeconds(1)), Timestamp.from(end));
        var data = new ObjectMapper().createObjectNode();
        data.putArray("items").add("不应进入观测正文");
        ToolExecutionResult result = ToolExecutionResult.success(call, "rag.search_knowledge", ToolResultStatus.SUCCESS,
            "已执行", data, 1).withCallDetails("{}", 9999);
        recorder.search(taskId, result);
        recorder.search(taskId, result);
        executor.runAll();
        Map<String, Object> row = row();
        assertThat(row).containsEntry("model_round", 9).containsEntry("tool_call_id", call)
            .containsEntry("status", "SUCCEEDED").containsEntry("result_count", 1)
            .containsEntry("duration_ms", 37L).containsEntry("stage_type", "KNOWLEDGE_SEARCH");
        assertThat(instant(row.get("started_at"))).isEqualTo(start);
        assertThat(instant(row.get("completed_at"))).isEqualTo(end);
        assertThat(nodeCount()).isEqualTo(1);
        assertThat(row.toString()).doesNotContain("不应进入观测正文");
    }

    /** 预检拒绝没有真实检索执行，不制造检索节点；旧记录关联继续为空。 */
    @Test
    void rejectedSearchDoesNotInventExecutionAndLegacyRowsRemainUnknown() {
        recorder.search(taskId, ToolExecutionResult.error("not-run", "rag.search_knowledge",
            ToolErrorType.PERMISSION_CHECK_UNAVAILABLE, false, 0));
        executor.runAll();
        assertThat(nodeCount()).isZero();
        jdbc.update("INSERT INTO task_stage_observation(tenant_id,task_id,stage_type,status,created_at) "
            + "VALUES(?,?,'CONTEXT_PREPARE','SUCCEEDED',?)", TENANT, taskId, Timestamp.from(Instant.now()));
        assertThat(row()).containsEntry("node_id", null).containsEntry("model_round", null)
            .containsEntry("tool_call_id", null).containsEntry("error_class", null).containsEntry("updated_at", null);
    }

    /** 从真实v17表结构升级，旧行不能因补全生命周期而被回填或删除。 */
    @Test
    void v18MigrationKeepsLegacyRowsAndAddsNullableIdentity() {
        jdbc.execute("ALTER TABLE task_stage_observation DROP INDEX uk_stage_node,"
            + "DROP INDEX idx_stage_task_round,DROP COLUMN node_id,DROP COLUMN model_round,"
            + "DROP COLUMN tool_call_id,DROP COLUMN error_class,DROP COLUMN updated_at");
        jdbc.update("INSERT INTO task_stage_observation(tenant_id,task_id,stage_type,status,duration_ms,created_at) "
            + "VALUES(?,?,'CONTEXT_PREPARE','SUCCEEDED',125,?)", TENANT, taskId,
            Timestamp.from(Instant.parse("2026-01-01T00:00:00Z")));
        Map<String, Object> before = row();
        applyV18Migration();
        Map<String, Object> migrated = row();
        assertThat(migrated).containsAllEntriesOf(before).containsEntry("node_id", null)
            .containsEntry("model_round", null).containsEntry("tool_call_id", null)
            .containsEntry("error_class", null).containsEntry("updated_at", null);
        assertThat(nodeCount()).isEqualTo(1);
        List<String> indexes = jdbc.queryForList("SELECT DISTINCT INDEX_NAME FROM information_schema.STATISTICS "
            + "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='task_stage_observation'", String.class);
        assertThat(indexes).contains("uk_stage_node", "idx_stage_task_round");
        Integer nonUnique = jdbc.queryForObject("SELECT MIN(NON_UNIQUE) FROM information_schema.STATISTICS "
            + "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='task_stage_observation' "
            + "AND INDEX_NAME='uk_stage_node'", Integer.class);
        assertThat(nonUnique).isZero();
    }

    /** 执行生产交付的真实增量资源，不在测试中复制另一份ALTER语句。 */
    private void applyV18Migration() {
        new ResourceDatabasePopulator(new ClassPathResource("db/agent-service-v18-observation-stage-lifecycle.sql"))
            .execute(jdbc.getDataSource());
    }

    /** 当前任务只应有一个阶段的用例统一读取，出现多行会使测试直接失败。 */
    private Map<String, Object> row() {
        return jdbc.queryForMap("SELECT * FROM task_stage_observation WHERE task_id=?", taskId);
    }

    /** 阶段计数按任务隔离，不受其他测试历史记录影响。 */
    private int nodeCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM task_stage_observation WHERE task_id=?",
            Integer.class, taskId);
    }

    /** JDBC日期转换使用绝对时间，不依赖地区时区。 */
    private Instant instant(Object value) {
        return value instanceof Timestamp timestamp ? timestamp.toInstant()
            : ((java.time.LocalDateTime) value).toInstant(java.time.ZoneOffset.UTC);
    }

    /** 测试专用执行器允许显式打乱写入先后，生产仍使用原有独立有界线程池。 */
    private static final class ControlledExecutor extends ObservationQueryExecutor {
        private final List<Runnable> pending = new ArrayList<>();

        /** 线程预算沿用默认测试配置，实际数据库操作由测试显式执行。 */
        private ControlledExecutor(SimpleMeterRegistry registry) {
            super(new ObservationProperties(), registry);
        }

        /** 暂存回调以构造可重复的异步乱序，无真实等待或随机睡眠。 */
        @Override
        public void observe(Runnable operation) {
            pending.add(operation);
        }

        /** 执行最早提交的写入，验证开始阶段已可读取。 */
        private void runFirst() {
            pending.remove(0).run();
        }

        /** 执行最后提交的终态，随后才能重放晚到的开始写入。 */
        private void runLast() {
            pending.remove(pending.size() - 1).run();
        }

        /** 按当前剩余顺序执行所有采集，测试不重复执行同一个回调。 */
        private void runAll() {
            while (!pending.isEmpty()) {
                runFirst();
            }
        }
    }
}
