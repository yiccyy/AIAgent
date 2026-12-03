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

/** 只选择可展示的执行元数据，原始用户消息、参数和工具结果从不进入管理响应。 */
@Repository
@ConditionalOnProperty(name = "app.observability.enabled", havingValue = "true")
public class ObservationTaskRepository {
    private static final String TASK_FIELDS = "t.id,t.status,t.outcome,t.mode_snapshot AS mode,"
        + "t.current_stage AS currentStage,GREATEST(t.model_request_count,(SELECT COUNT(*) "
        + "FROM observation_model_view m WHERE m.tenant_id=t.tenant_id AND m.task_id=t.id "
        + "AND m.purpose IN ('MAIN_LOOP','LEGACY_UNKNOWN'))) AS modelRequestCount,"
        + "t.system_prompt_hash AS promptHash,"
        + "t.error_code AS errorClass,t.started_at AS startedAt,t.completed_at AS completedAt,"
        + "TIMESTAMPDIFF(MICROSECOND,t.started_at,t.completed_at)/1000 AS durationMs";
    private final NamedParameterJdbcTemplate jdbc;
    private final ObservationCursor cursors;
    private RuntimeObservationRecorder recorder;

    /** 采集缺口与查询成功分开，时间线不能把丢记录显示为完整。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRecorder(RuntimeObservationRecorder recorder) {
        this.recorder = recorder;
    }

    /** 装配本组件需要的可信配置与数据访问依赖。 */
    public ObservationTaskRepository(JdbcTemplate jdbc, ObservationCursor cursors) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbc);
        this.cursors = cursors;
    }

    /** 绑定首次水位和最后排序键，动态状态变化由 snapshotAt 明示，不承诺事务快照。 */
    public Map<String, Object> tasks(ObservationAdmin admin, Map<String, String> input) {
        ObservationRange range = new ObservationRange(input);
        Map<String, Object> parameters = range.parameters(admin.getTenantId());
        String fingerprint = range.fingerprint(admin.getTenantId(), "tasks");
        String snapshot = Instant.now().toString();
        ObservationTaskFilter filter = new ObservationTaskFilter(range);
        String where = " WHERE " + filter.condition();
        if (input.containsKey("cursor")) {
            String[] cursor = cursors.decode(input.get("cursor"), fingerprint);
            snapshot = cursor[4];
            parameters.put("lastTime", Timestamp.from(Instant.parse(cursor[2])));
            parameters.put("lastId", cursor[3]);
            where += " AND (" + filter.sortTime() + "<:lastTime OR (" + filter.sortTime()
                + "=:lastTime AND t.id<:lastId))";
        }
        parameters.put("snapshot", Timestamp.from(Instant.parse(snapshot)));
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + TASK_FIELDS + "," + filter.sortTime()
            + " AS sortTime," + filter.matchedNode() + " AS matchedNodeId FROM agent_task t" + where
            + " AND " + filter.sortTime() + "<=:snapshot ORDER BY sortTime DESC,t.id DESC LIMIT :size", parameters);
        Map<String, Object> page = page(rows, range.getSize(), fingerprint, snapshot, "sortTime");
        page.put("range", range.view());
        return page;
    }

    /** 所有子资源先校验任务租户，跨租户 ID 与不存在 ID 使用相同响应。 */
    public Map<String, Object> task(ObservationAdmin admin, String id) {
        if (id.length() > 64) {
            throw ObservationException.notFound();
        }
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + TASK_FIELDS
            + " FROM agent_task t WHERE t.tenant_id=:tenant AND t.id=:task",
            Map.of("tenant", admin.getTenantId(), "task", id));
        if (rows.isEmpty()) {
            throw ObservationException.notFound();
        }
        return ObservationViews.row(rows.get(0));
    }

    /** 查询轻量摘要前复用任务授权，未知对象和跨租户对象保持相同404。 */
    public Map<String, Object> summary(ObservationAdmin admin, String id) {
        Map<String, Object> task = task(admin, id);
        return new ObservationTaskSummary(jdbc).read(admin.getTenantId(), id, task, capturePartial());
    }

    /** 先确认任务范围，再在数据库联合白名单事实并分页，不按日志猜测执行关系。 */
    public Map<String, Object> timeline(ObservationAdmin admin, String id, Map<String, String> input) {
        task(admin, id);
        return new ObservationTimelineRepository(jdbc, cursors).page(admin.getTenantId(), id, input,
            batchSql(), capturePartial());
    }

    /** 写入失败属于采集完整度，不能由成功读取已有行消除。 */
    private boolean capturePartial() {
        return recorder != null && recorder.writeFailures() > 0;
    }

    /** 初次详情保持有界，较长模型、工具和阶段列表通过子资源游标继续读取。 */
    public Map<String, Object> detail(ObservationAdmin admin, String id) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("task", task(admin, id));
        result.put("asOf", Instant.now().toString());
        boolean truncated = false;
        for (String kind : List.of("MODEL", "TOOL", "STAGE", "EVENT")) {
            Map<String, Object> page = records(admin, id, Map.of("kind", kind, "size", "100"));
            result.put(switch (kind) {
                case "MODEL" -> "models";
                case "TOOL" -> "tools";
                case "STAGE" -> "stages";
                default -> "events";
            }, page);
            truncated |= page.get("nextCursor") != null;
        }
        Map<String, Object> batchPage = records(admin, id, Map.of("kind", "BATCH", "size", "100"));
        result.put("batches", batchPage.get("items"));
        result.put("batchPage", batchPage);
        truncated |= batchPage.get("nextCursor") != null;
        result.put("truncated", truncated);
        result.put("sources", List.of(Map.of("source", "TASK_DB", "state", "OK")));
        return result;
    }

    /** 子资源包含逐工具分页，单个批次不会产生无界嵌套数组。 */
    public Map<String, Object> records(ObservationAdmin admin, String id, Map<String, String> input) {
        task(admin, id);
        int size;
        try {
            size = Integer.parseInt(input.getOrDefault("size", "50"));
        } catch (NumberFormatException exception) {
            throw ObservationException.invalid("分页大小无效");
        }
        if (size < 1 || size > 100) {
            throw ObservationException.invalid("每页最多一百项");
        }
        String kind = input.getOrDefault("kind", "MODEL");
        String[] definition = definition(kind);
        String batch = input.getOrDefault("batchNo", "");
        if (!batch.isEmpty() && (!"TOOL".equals(kind) || !batch.matches("[1-9][0-9]{0,8}"))) {
            throw ObservationException.invalid("批次筛选只支持工具明细中的正整数批次");
        }
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("tenant", admin.getTenantId());
        parameters.put("task", id);
        parameters.put("size", size + 1);
        String fingerprint = ObservationCrypto.hash(admin.getTenantId()
            + "|" + id + "|" + kind + "|" + size + "|" + batch);
        String snapshot = Instant.now().toString();
        String after = "";
        if (input.containsKey("cursor")) {
            String[] cursor = cursors.decode(input.get("cursor"), fingerprint);
            snapshot = cursor[4];
            parameters.put("lastTime", Timestamp.from(Instant.parse(cursor[2])));
            parameters.put("lastId", cursor[3]);
            after = " AND (q.createdAt<:lastTime OR (q.createdAt=:lastTime AND q.id<:lastId))";
        }
        parameters.put("snapshot", Timestamp.from(Instant.parse(snapshot)));
        if (!batch.isEmpty()) {
            parameters.put("batchNo", Integer.parseInt(batch));
            after += " AND q.batchNo=:batchNo";
        }
        String query = "SELECT * FROM (" + definition[0] + ") q WHERE q.createdAt<=:snapshot" + after
            + " ORDER BY q.createdAt DESC,q.id DESC LIMIT :size";
        return page(jdbc.queryForList(query, parameters), size, fingerprint, snapshot, "createdAt");
    }

    /** SQL 定义是固定白名单，不把浏览器传来的类型直接拼入表名或字段。 */
    private String[] definition(String kind) {
        String sql = switch (kind) {
            case "BATCH" -> batchSql();
            case "MODEL" -> "SELECT m.call_id AS id,m.call_id AS callId,m.model_round AS modelRound,"
                + "m.purpose,m.provider,m.model,m.model_version AS modelVersion,m.prompt_hash AS promptHash,"
                + "m.config_hash AS configHash,m.status,m.error_class AS errorClass,m.usage_source AS usageSource,"
                + "m.prompt_tokens AS promptTokens,m.completion_tokens AS completionTokens,"
                + "m.first_text_ms AS firstTextMs,m.duration_ms AS durationMs,m.started_at AS createdAt,"
                + "m.completed_at AS completedAt FROM observation_model_view m "
                + "WHERE m.tenant_id=:tenant AND m.task_id=:task";
            case "TOOL" -> "SELECT x.id,x.tool_call_id AS toolCallId,x.tool_name AS toolName,x.status,"
                + "x.attempts,x.call_index AS callIndex,x.queue_ms AS queueMs,x.duration_ms AS durationMs,"
                + "x.error_type AS errorClass,x.created_at AS createdAt,"
                + "x.started_at AS startedAt,x.completed_at AS completedAt,"
                + "COALESCE(x.batch_no,(SELECT MIN(e.tool_batch_no) FROM conversation_event e "
                + "WHERE e.task_id=x.task_id "
                + "AND e.tool_call_id=x.tool_call_id)) AS batchNo FROM tool_execution x "
                + "JOIN agent_task t ON t.id=x.task_id WHERE t.tenant_id=:tenant AND t.id=:task";
            case "STAGE" -> "SELECT id,stage_type AS type,status,duration_ms AS durationMs,"
                + "token_before AS tokenBefore,token_after AS tokenAfter,token_budget AS tokenBudget,"
                + "result_count AS resultCount,started_at AS startedAt,completed_at AS completedAt,"
                + "created_at AS createdAt FROM task_stage_observation WHERE tenant_id=:tenant AND task_id=:task";
            case "EVENT" -> eventSql();
            default -> throw ObservationException.invalid("不支持的明细类型");
        };
        return new String[] {sql};
    }

    /** 事件只投影实际子类型、阶段和安全错误码，原始event_data绝不进入管理响应。 */
    private String eventSql() {
        String type = "JSON_UNQUOTE(JSON_EXTRACT(e.event_data,'$.type'))";
        String stage = "JSON_UNQUOTE(JSON_EXTRACT(e.event_data,'$.stage'))";
        String error = "JSON_UNQUOTE(JSON_EXTRACT(e.event_data,'$.errorCode'))";
        return "SELECT e.id,e.event_sequence AS sequence,e.event_type AS type,e.event_source AS source,"
            + "CASE WHEN e.event_type='TASK_EVENT' THEN e.publish_status ELSE 'NOT_APPLICABLE' END AS publishStatus,"
            + "CASE WHEN " + type + " IN ('TASK_STARTED','CONTENT_DELTA','STAGE_CHANGED','TOOL_CALL_STARTED',"
            + "'TOOL_CALL_COMPLETED','TASK_COMPLETED','TASK_FAILED','TASK_CANCELLED','TASK_INTERRUPTED') THEN "
            + type + " ELSE NULL END AS eventType,CASE WHEN " + stage
            + " REGEXP '^[A-Z][A-Z0-9_]{0,39}$' THEN " + stage + " ELSE NULL END AS stage,"
            + "CASE WHEN " + error + " REGEXP '^[A-Z][A-Z0-9_]{0,63}$' THEN " + error
            + " ELSE NULL END AS errorClass,e.published_at AS publishedAt,e.created_at AS createdAt "
            + "FROM agent_event e JOIN agent_task t ON t.id=e.task_id WHERE t.tenant_id=:tenant AND t.id=:task";
    }

    /** 历史批次只能还原工具终态，真实回填屏障使用汇聚点提交的观测事实。 */
    private String batchSql() {
        return "SELECT CAST(b.batch_no AS CHAR) AS id,b.batch_no AS batchNo,b.planned_count AS plannedCount,"
            + "b.terminal_count AS terminalCount,COALESCE(b.planned_at,b.started_at) AS createdAt,"
            + "b.planned_at AS plannedAt,b.started_at AS startedAt,b.all_terminal_at AS allTerminalAt,"
            + "b.results_appended_at AS resultsAppendedAt,b.barrier_status AS barrierStatus,"
            + "b.duration_ms AS wallMs,'RECORDED' AS source FROM tool_batch_observation b "
            + "WHERE b.tenant_id=:tenant AND b.task_id=:task UNION ALL " + legacyBatchSql();
    }

    /** 旧记录只能由持久化关联还原成员终态，真实端点和回填状态未知时保持空值。 */
    private String legacyBatchSql() {
        return "SELECT CAST(e.batchNo AS CHAR) AS id,e.batchNo,COUNT(*) AS plannedCount,"
            + "SUM(x.status NOT IN ('PENDING','RUNNING')) AS terminalCount,MIN(x.created_at) AS createdAt,"
            + "NULL AS plannedAt,MIN(x.started_at) AS startedAt,"
            + "IF(SUM(x.status IN ('PENDING','RUNNING'))=0,MAX(x.completed_at),NULL) AS allTerminalAt,"
            + "NULL AS resultsAppendedAt,'UNKNOWN' AS barrierStatus,NULL AS wallMs,'DERIVED' AS source "
            + "FROM tool_execution x JOIN agent_task t ON t.id=x.task_id JOIN "
            + "(SELECT task_id,tool_call_id,MIN(tool_batch_no) AS batchNo FROM conversation_event "
            + "WHERE task_id=:task AND tool_batch_no IS NOT NULL AND tool_call_id IS NOT NULL "
            + "GROUP BY task_id,tool_call_id) e ON e.task_id=x.task_id AND e.tool_call_id=x.tool_call_id "
            + "WHERE t.tenant_id=:tenant AND t.id=:task AND NOT EXISTS (SELECT 1 FROM tool_batch_observation b "
            + "WHERE b.task_id=t.id AND b.batch_no=e.batchNo) GROUP BY e.batchNo";
    }

    /** 多取一项判断下一页；只把实际返回的最后排序键写进游标。 */
    private Map<String, Object> page(List<Map<String, Object>> source, int size, String fingerprint,
        String snapshot, String timeField) {
        boolean more = source.size() > size;
        List<Map<String, Object>> items = new ArrayList<>(source.subList(0, Math.min(size, source.size())));
        String next = null;
        if (more) {
            Map<String, Object> last = ObservationViews.row(items.get(items.size() - 1));
            next = cursors.encode(fingerprint, last.get(timeField).toString(), last.get("id").toString(), snapshot);
        }
        return ObservationViews.page(items, next, snapshot);
    }
}
