package com.aiagent.agent.observability.management;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/** 轻量任务摘要只读取计数和白名单事实，不提前加载长任务的全部明细。 */
final class ObservationTaskSummary {
    private final NamedParameterJdbcTemplate jdbc;

    /** 复用已在管理权限和查询预算内的JDBC访问。 */
    ObservationTaskSummary(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 1、读取任务白名单事实；2、独立聚合工具和压缩；3、保留各来源缺口，不将未知当作零。 */
    Map<String, Object> read(String tenant, String id, Map<String, Object> task, boolean capturePartial) {
        Map<String, Object> parameters = Map.of("tenant", tenant, "task", id);
        Map<String, Object> facts = jdbc.queryForMap("SELECT o.first_answer_ms AS firstAnswerMs,"
            + "o.first_answer_at AS firstAnswerAt FROM agent_task t LEFT JOIN task_observation o ON o.task_id=t.id "
            + "AND o.tenant_id=t.tenant_id WHERE t.tenant_id=:tenant AND t.id=:task", parameters);
        Map<String, Object> usage = jdbc.queryForMap("SELECT SUM(CASE WHEN usage_source='PROVIDER' "
            + "AND total_tokens IS NOT NULL THEN total_tokens ELSE NULL END) AS totalTokens,"
            + "COALESCE(SUM(usage_source<>'PROVIDER' OR total_tokens IS NULL),0) AS unknownUsageCount "
            + "FROM observation_model_view WHERE tenant_id=:tenant AND task_id=:task AND purpose<>'EVALUATION'",
            parameters);
        Map<String, Object> values = new LinkedHashMap<>(task);
        values.putAll(ObservationViews.row(facts));
        values.putAll(ObservationViews.row(usage));
        Map<String, Object> response = new LinkedHashMap<>();
        String now = Instant.now().toString();
        response.put("task", values);
        response.put("asOf", now);
        boolean usagePartial = ((Number) usage.get("unknownUsageCount")).longValue() > 0;
        List<Map<String, Object>> sources = new ArrayList<>(
            ObservationTimelineView.sources(capturePartial || usagePartial, now));
        readTools(parameters, response, sources, capturePartial, now);
        values.put("toolCallCount", ((Map<?, ?>) response.get("toolSummary")).get("callCount"));
        readCompression(parameters, task, response, sources, capturePartial, now);
        response.put("sources", sources);
        return response;
    }

    /** 工具来源单独降级，已完成任务不因工具统计不可用而无法查看其他摘要。 */
    private void readTools(Map<String, Object> parameters, Map<String, Object> response,
        List<Map<String, Object>> sources, boolean partial, String now) {
        String state = partial ? "PARTIAL" : "OK";
        try {
            Map<String, Object> row = jdbc.queryForMap("SELECT " + ObservationToolSummary.PROJECTION
                + " FROM tool_execution x JOIN agent_task t ON t.id=x.task_id "
                + "WHERE t.tenant_id=:tenant AND t.id=:task", parameters);
            response.put("toolSummary", ObservationToolSummary.view(row, partial));
        } catch (DataAccessException exception) {
            state = "UNAVAILABLE";
            response.put("toolSummary", ObservationToolSummary.unavailable());
        }
        sources.add(source("TOOL_DB", state, now));
    }

    /** 压缩只能读取阶段元数据，内部摘要模型不参与耗时累计。 */
    private void readCompression(Map<String, Object> parameters, Map<String, Object> task,
        Map<String, Object> response, List<Map<String, Object>> sources, boolean partial, String now) {
        String state = partial ? "PARTIAL" : "OK";
        try {
            response.put("compression", new ObservationCompressionSummary(jdbc).read(parameters, task, partial));
        } catch (DataAccessException exception) {
            state = "UNAVAILABLE";
            response.put("compression", ObservationCompressionSummary.unavailable());
        }
        sources.add(source("STAGE_DB", state, now));
    }

    /** 来源查询成功与业务记录完整性分开，水位未知时保持空。 */
    private Map<String, Object> source(String name, String state, String now) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("source", name);
        result.put("state", state);
        result.put("checkedAt", now);
        result.put("watermark", null);
        return result;
    }
}
