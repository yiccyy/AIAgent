package com.aiagent.agent.observability.management;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/** 同步压缩按阶段自身聚合，不重复累计内部摘要模型，不在内存加载长任务节点。 */
final class ObservationCompressionSummary {
    private static final String ACTUAL = "s.status<>'NOT_APPLICABLE'";
    private static final String TERMINAL = "s.status IN ('SUCCEEDED','FAILED','CANCELLED','TIMEOUT')";
    private static final String VALID = TERMINAL + " AND s.started_at IS NOT NULL AND s.completed_at IS NOT NULL"
        + " AND s.duration_ms>=0 AND s.completed_at>=s.started_at AND s.started_at>=:taskStart"
        + " AND s.completed_at<=:taskEnd AND s.duration_ms<=:taskDuration";
    private final NamedParameterJdbcTemplate jdbc;

    /** 复用管理查询池中的连接和超时预算。 */
    ObservationCompressionSummary(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 1、绑定可信任务区间；2、SQL去重并聚合；3、核对轮次覆盖；4、只对完整终态计算比例。 */
    Map<String, Object> read(Map<String, Object> parameters, Map<String, Object> task, boolean capturePartial) {
        Map<String, Object> query = new LinkedHashMap<>(parameters);
        Instant start = instant(task.get("startedAt"));
        Instant end = instant(task.get("completedAt"));
        boolean running = "RUNNING".equals(task.get("status"));
        query.put("taskStart", start == null ? null : Timestamp.from(start));
        query.put("taskEnd", Timestamp.from(end == null ? Instant.now() : end));
        query.put("taskDuration", start == null ? -1 : java.time.Duration.between(start,
            end == null ? Instant.now() : end).toMillis());
        query.put("running", running);
        Map<String, Object> row = jdbc.queryForMap(aggregateSql(), query);
        return view(row, task, capturePartial, running);
    }

    /** 稳定nodeId优先，旧记录用id；窗口只在数据库内运算，响应固定为一行聚合。 */
    private String aggregateSql() {
        return "WITH nodes AS (SELECT s.*,ROW_NUMBER() OVER (PARTITION BY "
            + "COALESCE(CONCAT('node:',s.node_id),CONCAT('legacy:',s.id)) ORDER BY s.id DESC) AS node_order "
            + "FROM task_stage_observation s WHERE s.tenant_id=:tenant AND s.task_id=:task "
            + "AND s.stage_type='CONTEXT_COMPRESS') SELECT COUNT(*) AS recordCount,"
            + "COALESCE(MAX(s.model_round),0) AS maxRound,"
            + "COUNT(DISTINCT CASE WHEN s.model_round>0 THEN s.model_round END) AS coveredRounds,"
            + "SUM(s.model_round IS NULL OR s.model_round<1) AS missingRounds,"
            + "SUM(" + ACTUAL + ") AS triggerCount,SUM(" + VALID + ") AS completedCount,"
            + "SUM(CASE WHEN " + VALID + " THEN s.duration_ms ELSE NULL END) AS totalDurationMs,"
            + "SUM(s.status='RUNNING' AND :running) AS activeCount,"
            + "SUM(" + ACTUAL + " AND NOT (s.status='RUNNING' AND :running) "
            + "AND NOT COALESCE((" + VALID + "),FALSE)) AS invalidCount,"
            + "(SELECT CONCAT('stage:',COALESCE(n.node_id,CAST(n.id AS CHAR))) FROM nodes n "
            + "WHERE n.node_order=1 AND n.status<>'NOT_APPLICABLE' "
            + "ORDER BY COALESCE(n.started_at,n.created_at),n.id LIMIT 1) AS firstNodeId "
            + "FROM nodes s WHERE s.node_order=1";
    }

    /** 有已知部分仍返回累计；缺覆盖、执行中和矛盾区间均不能生成完整任务占比。 */
    private Map<String, Object> view(Map<String, Object> row, Map<String, Object> task,
        boolean capturePartial, boolean running) {
        long records = number(row, "recordCount");
        long expected = Math.max(number(task, "modelRequestCount"), number(row, "maxRound"));
        long missing = Math.max(0, expected - number(row, "coveredRounds")) + number(row, "missingRounds")
            + number(row, "invalidCount");
        if (expected == 0) {
            missing++;
        }
        if (!running && (task.get("startedAt") == null || task.get("completedAt") == null
            || task.get("durationMs") == null || ((Number) task.get("durationMs")).doubleValue() < 0)) {
            missing++;
        }
        long triggered = number(row, "triggerCount");
        Number total = (Number) row.get("totalDurationMs");
        Number duration = (Number) task.get("durationMs");
        boolean invalidRatio = total != null && duration != null
            && (duration.doubleValue() <= 0 || total.doubleValue() > duration.doubleValue());
        missing += invalidRatio ? 1 : 0;
        String state = state(records, triggered, missing, capturePartial, running);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("state", state);
        result.put("triggerCount", triggered == 0 && !"NOT_APPLICABLE".equals(state) ? null : triggered);
        result.put("completedCount", number(row, "completedCount"));
        result.put("activeCount", number(row, "activeCount"));
        result.put("totalDurationMs", total == null ? null : total.longValue());
        result.put("durationRatio", ratio(total, duration, state, running));
        result.put("missingCount", missing);
        result.put("firstNodeId", row.get("firstNodeId"));
        return result;
    }

    /** 未触发必须同时有明确每轮观察，空历史记录只能标记未采集。 */
    private String state(long records, long triggered, long missing, boolean capturePartial, boolean running) {
        if (records == 0 && !capturePartial) {
            return "NOT_COLLECTED";
        }
        if (missing > 0 || capturePartial || running) {
            return "PARTIAL";
        }
        return triggered == 0 ? "NOT_APPLICABLE" : "OK";
    }

    /** 比例只解释同步关键路径成本；异常值保持未知，不钳成100%。 */
    private Map<String, Object> ratio(Number total, Number duration, String state, boolean running) {
        boolean known = "OK".equals(state) && !running && total != null && duration != null
            && duration.doubleValue() > 0 && total.doubleValue() <= duration.doubleValue();
        Map<String, Object> result = ObservationViews.metric(known ? total.doubleValue() / duration.doubleValue()
            : null, "ratio", state, known ? 1 : 0, "PARTIAL".equals(state) ? 1 : 0);
        result.put("numerator", total == null ? null : total.longValue());
        result.put("denominator", running ? null : duration);
        return result;
    }

    /** 来源不可用时各统计均为空，区别于完整的未触发观察。 */
    static Map<String, Object> unavailable() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("state", "UNAVAILABLE");
        for (String field : java.util.List.of("triggerCount", "completedCount", "activeCount", "totalDurationMs",
            "missingCount", "firstNodeId")) {
            result.put(field, null);
        }
        result.put("durationRatio", ObservationViews.metric(null, "ratio", "UNAVAILABLE", 0, 0));
        return result;
    }

    /** 任务投影已规范为绝对时间字符串，仍兼容内部测试直接传入时间。 */
    private Instant instant(Object value) {
        return value == null ? null : value instanceof Instant at ? at : Instant.parse(value.toString());
    }

    /** 聚合空SUM只用于计数，不改变原始耗时的空值。 */
    private long number(Map<String, Object> row, String key) {
        return ObservationToolSummary.number(row, key);
    }
}
