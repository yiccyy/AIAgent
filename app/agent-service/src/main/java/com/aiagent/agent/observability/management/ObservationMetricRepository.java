package com.aiagent.agent.observability.management;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** 基于租户授权的已提交事实聚合，缺失和未覆盖不伪装为零。 */
@Repository
@ConditionalOnProperty(name = "app.observability.enabled", havingValue = "true")
public class ObservationMetricRepository {
    private static final String TASK_SCOPE = " t.tenant_id=:tenant AND (:mode='ALL' OR t.mode_snapshot=:mode) ";
    private final NamedParameterJdbcTemplate jdbc;
    private RuntimeObservationRecorder recorder;

    /** 写入缺口属于采集完整度，不能把成功 SQL 查询等同于采集完整。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRecorder(RuntimeObservationRecorder recorder) {
        this.recorder = recorder;
    }

    /** 装配本组件需要的可信配置与数据访问依赖。 */
    public ObservationMetricRepository(JdbcTemplate jdbc) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbc);
    }

    /** 1、固定窗口；2、逐来源聚合；3、返回样本和缺口；4、保持执行与质量结果分离。 */
    public Map<String, Object> overview(ObservationAdmin admin, Map<String, String> input) {
        ObservationRange range = new ObservationRange(input);
        Map<String, Object> p = range.parameters(admin.getTenantId());
        Map<String, Object> metrics = new LinkedHashMap<>();
        List<Map<String, Object>> sources = new ArrayList<>();
        collect("TASK_DB", List.of("M01", "M02", "M03", "M04", "M05", "M06", "M07"),
            () -> taskMetrics(p, metrics), metrics, sources, p);
        collect("MODEL_DB", List.of("M08", "M09", "M17", "modelFirstText", "usageCoverage",
            "modelCallCount", "modelStates"),
            () -> modelMetrics(p, metrics), metrics, sources, p);
        collect("TOOL_DB", List.of("M10", "M11", "toolExecutionSuccessRate", "toolRanking", "toolStates"),
            () -> toolMetrics(p, metrics), metrics, sources, p);
        collect("STAGE_DB", List.of("M12", "M13", "M14"), () -> stageMetrics(p, metrics), metrics, sources, p);
        collect("QUALITY_DB", List.of("M15", "M16"), () -> qualityMetrics(p, metrics), metrics, sources, p);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("range", range.view());
        result.put("asOf", Instant.now().toString());
        result.put("metrics", metrics);
        result.put("sources", sources);
        return result;
    }

    /** 进入量按开始时间、终态按结束时间，运行中属于当前快照。 */
    private void taskMetrics(Map<String, Object> p, Map<String, Object> out) {
        long entered = count("SELECT COUNT(*) FROM agent_task t WHERE " + TASK_SCOPE
            + " AND t.started_at>=:from AND t.started_at<:to", p);
        List<Map<String, Object>> states = jdbc.queryForList("SELECT t.status,COUNT(*) AS count FROM agent_task t"
            + " WHERE " + TASK_SCOPE + " AND t.completed_at>=:from AND t.completed_at<:to GROUP BY t.status", p);
        long terminals = states.stream().mapToLong(row -> number(row.get("count"))).sum();
        long completed = states.stream().filter(row -> "COMPLETED".equals(row.get("status")))
            .mapToLong(row -> number(row.get("count"))).sum();
        out.put("M01", value(entered, "count", entered));
        out.put("M02", ObservationViews.ratio(completed, terminals));
        out.put("taskStates", states);
        long running = count("SELECT COUNT(*) FROM agent_task t WHERE " + TASK_SCOPE + " AND t.status='RUNNING'", p);
        out.put("M03", value(running, "count", running));
        problemMetrics(p, out);
        out.put("M06", duration("o.first_answer_ms", "agent_task t LEFT JOIN task_observation o ON o.task_id=t.id",
            TASK_SCOPE + " AND t.completed_at>=:from AND t.completed_at<:to", p));
        out.put("M07", duration("TIMESTAMPDIFF(MICROSECOND,t.started_at,t.completed_at)/1000", "agent_task t",
            TASK_SCOPE + " AND t.completed_at>=:from AND t.completed_at<:to", p));
    }

    /** 问题按窗口内终态任务组成队列，解决迁移必须属于同一队列且是首次真实迁移。 */
    private void problemMetrics(Map<String, Object> p, Map<String, Object> out) {
        String cohort = "SELECT DISTINCT t.problem_id FROM agent_task t WHERE " + TASK_SCOPE
            + " AND t.mode_snapshot='PROBLEM' AND t.problem_id IS NOT NULL"
            + " AND t.completed_at>=:from AND t.completed_at<:to";
        long total = count("SELECT COUNT(*) FROM (" + cohort + ") c", p);
        long known = count("SELECT COUNT(*) FROM (" + cohort + ") c WHERE EXISTS (SELECT 1 FROM "
            + "problem_status_observation h WHERE h.tenant_id=:tenant AND h.problem_id=c.problem_id "
            + "AND h.old_status IS NULL)", p);
        long resolved = count("SELECT COUNT(*) FROM (" + cohort + ") c WHERE EXISTS (SELECT 1 FROM "
            + "problem_status_observation h WHERE h.tenant_id=:tenant AND h.problem_id=c.problem_id "
            + "AND h.new_status='RESOLVED' AND h.created_at>=:from AND h.created_at<:to "
            + "AND NOT EXISTS (SELECT 1 FROM problem_status_observation old WHERE old.tenant_id=:tenant "
            + "AND old.problem_id=h.problem_id AND old.new_status='RESOLVED' AND old.id<h.id))", p);
        Map<String, Object> problem = ObservationViews.ratio(resolved, total);
        problem.put("missingCount", total - known);
        if (known < total) {
            problem.put("state", known == 0 ? "NOT_COLLECTED" : "PARTIAL");
            if (known == 0) {
                problem.put("value", null);
            }
        }
        out.put("M04", problem);
        Map<String, Object> tasks = jdbc.queryForMap("SELECT COUNT(*) AS total,COUNT(t.outcome) AS known,"
            + "SUM(t.outcome='RESOLVED') AS resolved FROM agent_task t WHERE " + TASK_SCOPE
            + " AND t.mode_snapshot='PROBLEM' AND t.completed_at>=:from AND t.completed_at<:to", p);
        Map<String, Object> declared = ObservationViews.ratio(number(tasks.get("resolved")),
            number(tasks.get("known")));
        declared.put("missingCount", number(tasks.get("total")) - number(tasks.get("known")));
        if (number(tasks.get("total")) > number(tasks.get("known"))) {
            declared.put("state", "PARTIAL");
        }
        if ("KNOWLEDGE".equals(p.get("mode"))) {
            problem.put("state", "NOT_APPLICABLE");
            declared.put("state", "NOT_APPLICABLE");
        }
        out.put("M05", declared);
    }

    /** 按模型终态时间统计真实调用，评测用途默认单列。 */
    private void modelMetrics(Map<String, Object> p, Map<String, Object> out) {
        String from = "observation_model_view m LEFT JOIN agent_task t ON t.id=m.task_id";
        String where = "m.tenant_id=:tenant AND m.completed_at>=:from AND m.completed_at<:to"
            + " AND m.purpose<>'EVALUATION' AND (:mode='ALL' OR m.mode_snapshot=:mode)";
        out.put("M08", duration("m.duration_ms", from, where, p));
        out.put("modelFirstText", duration("m.first_text_ms", from, where, p));
        Map<String, Object> row = jdbc.queryForMap("SELECT COUNT(*) AS total,"
            + "SUM(m.status IN ('FAILED','TIMEOUT','CANCELLED','UNKNOWN')) AS failed,"
            + "SUM(m.status NOT IN ('PENDING','RUNNING')) AS terminal,"
            + "SUM(m.usage_source='PROVIDER' AND m.prompt_tokens IS NOT NULL "
            + "AND m.completion_tokens IS NOT NULL AND m.total_tokens IS NOT NULL) AS known FROM "
            + from + " WHERE " + where, p);
        out.put("modelCallCount", value(number(row.get("total")), "count", number(row.get("total"))));
        out.put("modelStates", jdbc.queryForList("SELECT m.status,COUNT(*) AS count FROM " + from
            + " WHERE " + where + " GROUP BY m.status ORDER BY m.status", p));
        out.put("M09", ObservationViews.ratio(number(row.get("failed")), number(row.get("terminal"))));
        out.put("usageCoverage", ObservationViews.ratio(number(row.get("known")), number(row.get("total"))));
        long known = number(row.get("known"));
        long total = number(row.get("total"));
        Long tokens = known == 0 ? null : count("SELECT SUM(m.total_tokens) FROM " + from
            + " WHERE " + where + " AND m.usage_source='PROVIDER' AND m.prompt_tokens IS NOT NULL "
            + "AND m.completion_tokens IS NOT NULL AND m.total_tokens IS NOT NULL", p);
        out.put("M17", ObservationViews.metric(tokens, "token", total == 0 ? "NO_DATA"
            : known < total ? "PARTIAL" : "OK", total, total - known));
    }

    /** 按工具终态时间聚合各状态和执行分布。 */
    private void toolMetrics(Map<String, Object> p, Map<String, Object> out) {
        String from = "tool_execution x JOIN agent_task t ON t.id=x.task_id";
        String where = TASK_SCOPE + " AND x.completed_at>=:from AND x.completed_at<:to";
        List<Map<String, Object>> states = jdbc.queryForList("SELECT x.status,COUNT(*) AS count FROM "
            + from + " WHERE " + where + " GROUP BY x.status", p);
        long calls = states.stream().mapToLong(row -> number(row.get("count"))).sum();
        out.put("M10", value(calls, "count", calls));
        out.put("toolStates", states);
        // 未实际开始的拒绝没有执行耗时，不能用持久化兼容值0污染延迟分布。
        out.put("M11", duration("x.duration_ms", from, where + " AND x.started_at IS NOT NULL", p));
        Map<String, Object> execution = jdbc.queryForMap("SELECT " + ObservationToolSummary.PROJECTION
            + " FROM " + from + " WHERE " + where, p);
        out.put("toolExecutionSuccessRate", ObservationToolSummary.rate(execution));
        List<Map<String, Object>> ranking = jdbc.queryForList("SELECT x.tool_name AS name,COUNT(*) AS count,"
            + "SUM(x.status='SUCCEEDED') AS succeeded," + ObservationToolSummary.PROJECTION
            + ",AVG(CASE WHEN x.started_at IS NOT NULL THEN x.duration_ms END) AS averageMs FROM " + from
            + " WHERE " + where + " GROUP BY x.tool_name ORDER BY count DESC,x.tool_name LIMIT 100", p);
        ranking.forEach(row -> {
            row.put("executionSuccessRate", ObservationToolSummary.rate(row));
            row.remove("callCount");
            row.remove("succeededCount");
            row.remove("nonSuccessCount");
            row.remove("missingExecutionCount");
            row.remove("unknownCount");
        });
        out.put("toolRanking", ranking);
    }

    /** 分别统计上下文、检索及事件可靠性，未执行与缺失保持不同状态。 */
    private void stageMetrics(Map<String, Object> p, Map<String, Object> out) {
        List<Map<String, Object>> stages = jdbc.queryForList("SELECT s.stage_type AS type,COUNT(*) AS count,"
            + "AVG(s.duration_ms) AS averageMs,SUM(s.status='FAILED') AS failed FROM task_stage_observation s "
            + "JOIN agent_task t ON t.id=s.task_id WHERE " + TASK_SCOPE
            + " AND s.created_at>=:from AND s.created_at<:to GROUP BY s.stage_type", p);
        out.put("stages", stages);
        String from = "task_stage_observation s JOIN agent_task t ON t.id=s.task_id";
        String where = TASK_SCOPE + " AND s.created_at>=:from AND s.created_at<:to";
        Map<String, Object> compression = duration("s.duration_ms", from,
            where + " AND s.stage_type='CONTEXT_COMPRESS' AND s.status<>'NOT_APPLICABLE'", p);
        long notApplied = count("SELECT COUNT(*) FROM " + from + " WHERE " + where
            + " AND s.stage_type='CONTEXT_COMPRESS' AND s.status='NOT_APPLICABLE'", p);
        if (number(compression.get("sampleCount")) == 0 && number(compression.get("missingCount")) == 0
            && notApplied > 0) {
            compression.put("state", "NOT_APPLICABLE");
        }
        out.put("M12", compression);
        contextMetrics(p, out, from, where);
        out.put("M13", duration("s.duration_ms", from, where
            + " AND s.stage_type IN ('KNOWLEDGE_SEARCH','SERVICE_ENTRY_SEARCH')", p));
        searchMetrics(p, out, from, where);
        // 工具审计事件只用于留痕，不进入Redis投递；只能统计真正的任务事件Outbox。
        Map<String, Object> events = jdbc.queryForMap("SELECT COUNT(*) AS pending,"
            + "MAX(TIMESTAMPDIFF(SECOND,e.created_at,UTC_TIMESTAMP(6))) AS oldestSeconds FROM agent_event e "
            + "JOIN agent_task t ON t.id=e.task_id WHERE " + TASK_SCOPE
            + " AND e.event_type='TASK_EVENT' AND e.publish_status<>'PUBLISHED'", p);
        out.put("M14", value(number(events.get("pending")), "count", number(events.get("pending"))));
        out.put("oldestEventSeconds", events.get("oldestSeconds"));
        out.put("eventDispatchMs", duration("TIMESTAMPDIFF(MICROSECOND,e.created_at,e.published_at)/1000",
            "agent_event e JOIN agent_task t ON t.id=e.task_id", TASK_SCOPE
                + " AND e.event_type='TASK_EVENT' AND e.published_at>=:from AND e.published_at<:to", p));
        long overdue = count("SELECT COUNT(*) FROM agent_task t WHERE " + TASK_SCOPE
            + " AND t.status='RUNNING' AND t.heartbeat_deadline_at<UTC_TIMESTAMP(6)", p);
        out.put("heartbeatOverdue", value(overdue, "count", overdue));
    }

    /** 估算节省率与真实 Token、费用分开；未执行压缩不计入节省率分母。 */
    private void contextMetrics(Map<String, Object> p, Map<String, Object> out, String from, String where) {
        Map<String, Object> row = jdbc.queryForMap("SELECT COUNT(*) AS total,"
            + "SUM(CASE WHEN s.status='SUCCEEDED' AND s.token_after IS NOT NULL "
            + "THEN s.token_before END) AS beforeTokens,"
            + "SUM(CASE WHEN s.status='SUCCEEDED' THEN s.token_after END) AS afterTokens,"
            + "AVG(s.token_budget) AS averageBudget,SUM(s.status='FAILED') AS rejected FROM " + from
            + " WHERE " + where + " AND s.stage_type='CONTEXT_COMPRESS' AND s.status<>'NOT_APPLICABLE'", p);
        out.put("contextSavingsRate", ObservationViews.ratio(Math.max(0,
            number(row.get("beforeTokens")) - number(row.get("afterTokens"))), number(row.get("beforeTokens"))));
        out.put("contextBudget", row.get("averageBudget"));
        out.put("contextRejected", number(row.get("rejected")));
    }

    /** 空结果率仅使用成功且明确知道结果数的检索，失败与结果数未知分别保留。 */
    private void searchMetrics(Map<String, Object> p, Map<String, Object> out, String from, String where) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT s.stage_type AS type,COUNT(*) AS total,"
            + "SUM(s.status='FAILED') AS failed,SUM(s.status='SUCCEEDED' AND s.result_count IS NOT NULL) AS known,"
            + "SUM(s.status='SUCCEEDED' AND s.result_count=0) AS emptyCount FROM " + from
            + " WHERE " + where + " AND s.stage_type IN ('KNOWLEDGE_SEARCH','SERVICE_ENTRY_SEARCH')"
            + " GROUP BY s.stage_type", p);
        out.put("searchTypes", rows);
        long total = rows.stream().mapToLong(row -> number(row.get("total"))).sum();
        long failed = rows.stream().mapToLong(row -> number(row.get("failed"))).sum();
        long known = rows.stream().mapToLong(row -> number(row.get("known"))).sum();
        long empty = rows.stream().mapToLong(row -> number(row.get("emptyCount"))).sum();
        Map<String, Object> rate = ObservationViews.ratio(empty, known);
        rate.put("missingCount", total - failed - known);
        if (total - failed > known) {
            rate.put("state", "PARTIAL");
        }
        out.put("searchEmptyRate", rate);
        out.put("searchFailureRate", ObservationViews.ratio(failed, total));
    }

    /** 分别计算反馈创建窗口的人工确认率和任务终态窗口的覆盖率。 */
    private void qualityMetrics(Map<String, Object> p, Map<String, Object> out) {
        Map<String, Object> feedback = jdbc.queryForMap("SELECT COUNT(*) AS total,"
            + "SUM(f.label='CONFIRMED_RESOLVED') AS resolved FROM task_feedback f JOIN agent_task t ON t.id=f.task_id "
            + "WHERE " + TASK_SCOPE + " AND f.created_at>=:from AND f.created_at<:to", p);
        out.put("M15", ObservationViews.ratio(number(feedback.get("resolved")), number(feedback.get("total"))));
        Map<String, Object> coverage = jdbc.queryForMap("SELECT COUNT(*) AS total,COUNT(f.id) AS annotated FROM "
            + "agent_task t LEFT JOIN task_feedback f ON f.task_id=t.id AND f.tenant_id=t.tenant_id WHERE "
            + TASK_SCOPE + " AND t.mode_snapshot='PROBLEM' AND t.completed_at>=:from AND t.completed_at<:to", p);
        out.put("feedbackCoverage", ObservationViews.ratio(number(coverage.get("annotated")),
            number(coverage.get("total"))));
        evaluationMetrics(p, out);
    }

    /** 按模式筛选评测时只使用已验证关联任务的样本，未映射样本单列缺失。 */
    private void evaluationMetrics(Map<String, Object> p, Map<String, Object> out) {
        if (!"ALL".equals(p.get("mode"))) {
            Map<String, Object> row = jdbc.queryForMap("SELECT COUNT(*) AS total,SUM(s.passed) AS passed FROM "
                + "evaluation_sample s JOIN agent_task t ON t.id=s.task_id AND t.tenant_id=s.tenant_id WHERE "
                + TASK_SCOPE + " AND s.created_at>=:from AND s.created_at<:to", p);
            long missing = count("SELECT COUNT(*) FROM evaluation_sample s WHERE s.tenant_id=:tenant "
                + "AND s.task_id IS NULL AND s.created_at>=:from AND s.created_at<:to", p);
            Map<String, Object> result = ObservationViews.ratio(number(row.get("passed")), number(row.get("total")));
            result.put("missingCount", missing);
            if (missing > 0) {
                result.put("state", "PARTIAL");
            }
            out.put("M16", result);
            return;
        }
        Map<String, Object> evaluation = jdbc.queryForMap("SELECT SUM(sample_count) AS total,"
            + "SUM(passed_count) AS passed FROM evaluation_run WHERE tenant_id=:tenant "
            + "AND created_at>=:from AND created_at<:to", p);
        out.put("M16", ObservationViews.ratio(number(evaluation.get("passed")), number(evaluation.get("total"))));
    }

    /** 在数据库聚合固定桶，再按桶计算分位数，不加载任意数量明细到内存。 */
    private Map<String, Object> duration(String expression, String from, String where, Map<String, Object> p) {
        long[] bounds = {50, 100, 250, 500, 1000, 2000, 5000, 10000, 30000, 60000, 120000, 300000, 900000};
        StringBuilder select = new StringBuilder("SELECT COUNT(*) AS total,SUM(CASE WHEN ").append(expression)
            .append(">=0 THEN 1 ELSE 0 END) AS known");
        for (int index = 0; index < bounds.length; index++) {
            select.append(",SUM(CASE WHEN ").append(expression).append(" BETWEEN 0 AND ")
                .append(bounds[index]).append(" THEN 1 ELSE 0 END) AS b").append(index);
        }
        Map<String, Object> row = jdbc.queryForMap(select + " FROM " + from + " WHERE " + where, p);
        long known = number(row.get("known"));
        Long p95 = percentile(row, bounds, known, 0.95);
        Map<String, Object> result = ObservationViews.metric(p95, "ms", number(row.get("total")) == 0 ? "NO_DATA"
            : known == 0 || p95 == null || known < number(row.get("total")) ? "PARTIAL" : "OK",
            known, number(row.get("total")) - known);
        result.put("p50", percentile(row, bounds, known, 0.50));
        result.put("p95", p95);
        result.put("method", "HISTOGRAM");
        return result;
    }

    /** 超过最大有限桶时返回未知上界，不把无穷大伪装成最大桶值。 */
    private Long percentile(Map<String, Object> row, long[] bounds, long count, double quantile) {
        if (count == 0) {
            return null;
        }
        for (int index = 0; index < bounds.length; index++) {
            if (number(row.get("b" + index)) >= Math.ceil(count * quantile)) {
                return bounds[index];
            }
        }
        return null;
    }

    /** 趋势只允许固定指标与粒度，并限制最多四百桶。 */
    public Map<String, Object> trends(ObservationAdmin admin, Map<String, String> input) {
        ObservationRange range = new ObservationRange(input);
        String step = input.getOrDefault("step", "1h");
        int seconds = switch (step) {
            case "5m" -> 300;
            case "1h" -> 3600;
            case "1d" -> 86400;
            default -> throw ObservationException.invalid("不支持的趋势粒度");
        };
        if (java.time.Duration.between(range.getFrom(), range.getTo()).getSeconds() / seconds > 400) {
            throw ObservationException.invalid("趋势超过四百桶，请扩大粒度");
        }
        String metric = input.getOrDefault("metric", "M01");
        if (!List.of("M01", "M02").contains(metric)) {
            throw ObservationException.invalid("不支持的趋势指标");
        }
        boolean terminal = "M02".equals(metric);
        String time = terminal ? "t.completed_at" : "t.started_at";
        String expression = terminal ? "SUM(t.status='COMPLETED')/COUNT(*)" : "COUNT(*)";
        Map<String, Object> p = range.parameters(admin.getTenantId());
        p.put("step", seconds);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT FLOOR(UNIX_TIMESTAMP(" + time + ")/:step)*:step"
            + " AS epoch," + expression + " AS value,COUNT(*) AS sampleCount FROM agent_task t WHERE "
            + TASK_SCOPE + " AND " + time + ">=:from AND " + time + "<:to GROUP BY epoch ORDER BY epoch LIMIT 400", p);
        List<Map<String, Object>> points = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            points.add(Map.of("at", Instant.ofEpochSecond(number(row.get("epoch"))).toString(),
                "value", row.get("value"), "sampleCount", number(row.get("sampleCount"))));
        }
        return Map.of("range", range.view(), "asOf", Instant.now().toString(), "points", points, "metric", metric);
    }

    /** 读取数据库聚合计数，空聚合按零项处理。 */
    private long count(String sql, Map<String, Object> parameters) {
        Long result = jdbc.queryForObject(sql, parameters, Long.class);
        return result == null ? 0 : result;
    }

    /** 只接受数据库数字，空SUM作为零项用于计数公式。 */
    private long number(Object value) {
        return value instanceof Number number ? number.longValue() : 0;
    }

    /** 构造完整的计数指标，零项是有效计数。 */
    private Map<String, Object> value(long value, String unit, long samples) {
        return ObservationViews.metric(value, unit, "OK", samples, 0);
    }

    /** 独立来源失败仅清空该来源卡片，缺口不会被成功查询掩盖。 */
    private void collect(String name, List<String> keys, Runnable operation, Map<String, Object> metrics,
        List<Map<String, Object>> sources, Map<String, Object> parameters) {
        if (Thread.currentThread().isInterrupted()) {
            throw new ObservationException(504, "OBS_QUERY_TIMEOUT", "查询已超过等待时间");
        }
        String state = "OK";
        Object watermark = null;
        try {
            operation.run();
            watermark = watermark(name, parameters);
            for (String key : keys) {
                Object value = metrics.get(key);
                updateMetric(value, watermark, false);
            }
            if (recorder != null && recorder.writeFailures() > 0 && !"TASK_DB".equals(name)) {
                state = "PARTIAL";
                for (String key : keys) {
                    Object value = metrics.get(key);
                    updateMetric(value, watermark, true);
                }
            }
        } catch (org.springframework.dao.DataAccessException exception) {
            state = "UNAVAILABLE";
            for (String key : keys) {
                // 分布数组保持类型稳定，缺口由来源状态表达，不能返回伪造的零分布。
                metrics.put(key, List.of("modelStates", "toolStates", "toolRanking").contains(key) ? List.of()
                    : ObservationViews.metric(null, unit(key), state, 0, 0));
            }
        }
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("source", name);
        source.put("state", state);
        source.put("checkedAt", Instant.now().toString());
        source.put("watermark", watermark);
        sources.add(source);
    }

    /** 排名中的嵌套成功率也绑定来源水位和采集缺口，不能只处理顶层卡片。 */
    @SuppressWarnings("unchecked")
    private void updateMetric(Object value, Object watermark, boolean partial) {
        if (value instanceof List<?> rows) {
            rows.forEach(row -> updateMetric(row, watermark, partial));
        } else if (value instanceof Map<?, ?> map) {
            Map<String, Object> writable = (Map<String, Object>) map;
            if (writable.containsKey("state")) {
                writable.put("watermark", watermark);
                if (partial && !"UNAVAILABLE".equals(writable.get("state"))) {
                    writable.put("state", "PARTIAL");
                }
            } else if (writable.containsKey("executionSuccessRate")) {
                updateMetric(writable.get("executionSuccessRate"), watermark, partial);
            }
        }
    }

    /** 水位是实际持久化时间，检查时刻单列，空表不能伪装成刚采集到业务样本。 */
    private Object watermark(String name, Map<String, Object> parameters) {
        if ("MODEL_DB".equals(name) || "QUALITY_DB".equals(name)) {
            String sql = "MODEL_DB".equals(name)
                ? "SELECT MAX(COALESCE(completed_at,started_at)) FROM observation_model_view WHERE tenant_id=:tenant"
                : "SELECT MAX(at) FROM (SELECT updated_at AS at FROM task_feedback WHERE tenant_id=:tenant "
                    + "UNION ALL SELECT created_at AS at FROM evaluation_run WHERE tenant_id=:tenant) q";
            Timestamp result = jdbc.queryForObject(sql, parameters, Timestamp.class);
            return result == null ? null : result.toInstant().toString();
        }
        String source = switch (name) {
            case "TASK_DB" -> "agent_task";
            case "MODEL_DB" -> "model_call_observation";
            case "TOOL_DB" -> "tool_execution";
            case "STAGE_DB" -> "task_stage_observation";
            default -> "task_feedback";
        };
        String column = "STAGE_DB".equals(name) ? "created_at" : "updated_at";
        String tenant = "TOOL_DB".equals(name)
            ? "task_id IN (SELECT id FROM agent_task WHERE tenant_id=:tenant)" : "tenant_id=:tenant";
        Timestamp result = jdbc.queryForObject("SELECT MAX(" + column + ") FROM " + source + " WHERE " + tenant,
            parameters, Timestamp.class);
        return result == null ? null : result.toInstant().toString();
    }

    /** 来源不可用仍返回正确单位，前端不能把未知值格式化成零。 */
    private String unit(String key) {
        return switch (key) {
            case "M02", "M04", "M05", "M09", "M15", "M16", "usageCoverage", "toolExecutionSuccessRate" -> "ratio";
            case "M06", "M07", "M08", "M11", "M12", "M13", "modelFirstText" -> "ms";
            case "M17" -> "token";
            default -> "count";
        };
    }
}
