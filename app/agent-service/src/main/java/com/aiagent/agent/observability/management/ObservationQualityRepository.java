package com.aiagent.agent.observability.management;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

/** 人工反馈、评测与费用各自保留事实来源，不覆写模型结论。 */
@Repository
@ConditionalOnProperty(name = "app.observability.enabled", havingValue = "true")
public class ObservationQualityRepository {
    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ObservationTaskRepository tasks;
    private final ObservationAuthService auth;
    private final ObservationCursor cursors;

    /** 装配本组件需要的可信配置与数据访问依赖。 */
    public ObservationQualityRepository(JdbcTemplate jdbc,
        org.springframework.transaction.PlatformTransactionManager manager, ObservationTaskRepository tasks,
        ObservationAuthService auth, ObservationCursor cursors) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbc);
        this.transactions = new TransactionTemplate(manager);
        this.tasks = tasks;
        this.auth = auth;
        this.cursors = cursors;
    }

    /** 当前无反馈时返回零版本，标签为空，而不是自动赋予正面评价。 */
    public Map<String, Object> current(ObservationAdmin admin, String taskId) {
        tasks.task(admin, taskId);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT label,version,updated_at AS updatedAt"
            + " FROM task_feedback WHERE tenant_id=:tenant AND task_id=:task",
            Map.of("tenant", admin.getTenantId(), "task", taskId));
        if (!rows.isEmpty()) {
            return ObservationViews.row(rows.get(0));
        }
        Map<String, Object> empty = new LinkedHashMap<>();
        empty.put("label", null);
        empty.put("version", 0);
        return empty;
    }

    /** 1、校验任务范围；2、CAS 更新；3、追加历史与审计；4、一起提交。 */
    public Map<String, Object> feedback(ObservationAdmin admin, String taskId, String label, int version) {
        tasks.task(admin, taskId);
        if (label == null || !Set.of("CONFIRMED_RESOLVED", "NOT_RESOLVED", "UNSURE").contains(label) || version < 0) {
            throw ObservationException.invalid("反馈标签或版本无效");
        }
        try {
            return transactions.execute(status -> {
                List<Map<String, Object>> locked = jdbc.queryForList("SELECT id FROM agent_task "
                    + "WHERE tenant_id=:tenant AND id=:task FOR UPDATE",
                    Map.of("tenant", admin.getTenantId(), "task", taskId));
                if (locked.isEmpty()) {
                    throw ObservationException.notFound();
                }
                return saveFeedback(admin, taskId, label, version);
            });
        } catch (DuplicateKeyException | ConcurrencyFailureException exception) {
            throw new ObservationException(409, "OBS_VERSION_CONFLICT", "反馈已被修改，请刷新后重新确认");
        }
    }

    /** 保存当前版本、只追加历史与审计，任一步失败整体回滚。 */
    private Map<String, Object> saveFeedback(ObservationAdmin admin, String taskId, String label, int version) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("tenant", admin.getTenantId());
        p.put("task", taskId);
        p.put("label", label);
        p.put("version", version);
        p.put("now", Timestamp.from(Instant.now()));
        List<Map<String, Object>> previous = jdbc.queryForList("SELECT label FROM task_feedback "
            + "WHERE tenant_id=:tenant AND task_id=:task FOR UPDATE", p);
        int changed;
        if (version == 0) {
            changed = previous.isEmpty() ? jdbc.update("INSERT INTO task_feedback"
                + "(tenant_id,task_id,label,version,created_at,updated_at) "
                + "VALUES(:tenant,:task,:label,1,:now,:now)", p) : 0;
        } else {
            changed = jdbc.update("UPDATE task_feedback SET label=:label,version=version+1,updated_at=:now "
                + "WHERE tenant_id=:tenant AND task_id=:task AND version=:version", p);
        }
        if (changed != 1) {
            throw new ObservationException(409, "OBS_VERSION_CONFLICT", "反馈已被修改，请刷新后重新确认");
        }
        p.put("old", previous.isEmpty() ? null : previous.get(0).get("label"));
        p.put("actor", admin.getUsername());
        jdbc.update("INSERT INTO task_feedback_audit(tenant_id,task_id,actor,old_label,new_label,version,created_at) "
            + "VALUES(:tenant,:task,:actor,:old,:label,:version+1,:now)", p);
        auth.audit(admin, "FEEDBACK", taskId, "SUCCEEDED");
        return current(admin, taskId);
    }

    /** 列表和历史使用已加密的键集游标，不使用可增长 offset。 */
    public Map<String, Object> list(ObservationAdmin admin, String resource, String taskId, Map<String, String> input) {
        ObservationRange range = new ObservationRange(input);
        Map<String, Object> p = range.parameters(admin.getTenantId());
        String sql = definition(resource);
        if (taskId != null) {
            tasks.task(admin, taskId);
            p.put("task", taskId);
        }
        boolean history = "history".equals(resource);
        String fingerprint = history ? ObservationCrypto.hash(admin.getTenantId() + "|history|" + taskId
            + "|" + range.getSize()) : range.fingerprint(admin.getTenantId(), resource + "|" + taskId);
        String snapshot = Instant.now().toString();
        String condition = "";
        if (input.containsKey("cursor")) {
            String[] cursor = cursors.decode(input.get("cursor"), fingerprint);
            snapshot = cursor[4];
            p.put("lastTime", Timestamp.from(Instant.parse(cursor[2])));
            p.put("lastId", cursor[3]);
            condition = " AND (q.createdAt<:lastTime OR (q.createdAt=:lastTime AND q.id<:lastId))";
        }
        p.put("snapshot", Timestamp.from(Instant.parse(snapshot)));
        String window = history ? "" : "q.createdAt>=:from AND q.createdAt<:to AND ";
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM (" + sql + ") q "
            + "WHERE " + window + "q.createdAt<=:snapshot" + condition
            + " ORDER BY q.createdAt DESC,q.id DESC LIMIT :size", p);
        String next = null;
        if (rows.size() > range.getSize()) {
            rows = rows.subList(0, range.getSize());
            Map<String, Object> last = ObservationViews.row(rows.get(rows.size() - 1));
            next = cursors.encode(fingerprint, last.get("createdAt").toString(), last.get("id").toString(), snapshot);
        }
        Map<String, Object> result = ObservationViews.page(rows, next, snapshot);
        result.put("range", range.view());
        result.put("state", rows.isEmpty() ? "NO_DATA" : "OK");
        return result;
    }

    /** 查询资源使用固定字段白名单，拒绝任意表名和敏感正文。 */
    private String definition(String resource) {
        return switch (resource) {
            case "feedback" -> "SELECT id,task_id AS taskId,label,version,created_at AS createdAt,"
                + "updated_at AS updatedAt FROM task_feedback WHERE tenant_id=:tenant";
            case "history" -> "SELECT id,old_label AS oldLabel,new_label AS label,version,created_at AS createdAt"
                + " FROM task_feedback_audit WHERE tenant_id=:tenant AND task_id=:task";
            case "evaluations" -> "SELECT id,dataset_version AS datasetVersion,"
                + "implementation_hash AS implementationHash,"
                + "sample_count AS sampleCount,passed_count AS passedCount,created_at AS createdAt"
                + " FROM evaluation_run WHERE tenant_id=:tenant";
            default -> throw ObservationException.invalid("不支持的查询资源");
        };
    }

    /** 单个评测只返回经过核验的运行元数据，跨租户和不存在使用相同的 404。 */
    public Map<String, Object> evaluation(ObservationAdmin admin, String runId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id,dataset_version AS datasetVersion,"
            + "implementation_hash AS implementationHash,source_hash AS sourceHash,sample_count AS sampleCount,"
            + "passed_count AS passedCount,created_at AS createdAt FROM evaluation_run "
            + "WHERE tenant_id=:tenant AND id=:run", Map.of("tenant", admin.getTenantId(), "run", runId));
        if (rows.isEmpty()) {
            throw ObservationException.notFound();
        }
        return ObservationViews.row(rows.get(0));
    }

    /** 样本只含有限结果元数据，游标绑定租户、运行和页大小，不返回原始回答。 */
    public Map<String, Object> samples(ObservationAdmin admin, String runId, Map<String, String> input) {
        evaluation(admin, runId);
        int size;
        try {
            size = Integer.parseInt(input.getOrDefault("size", "20"));
        } catch (NumberFormatException exception) {
            throw ObservationException.invalid("样本分页大小无效");
        }
        if (size < 1 || size > 100) {
            throw ObservationException.invalid("样本每页最多一百项");
        }
        String fingerprint = ObservationCrypto.hash(admin.getTenantId()
            + "|samples|" + runId + "|" + size);
        Map<String, Object> p = new LinkedHashMap<>(Map.of("tenant", admin.getTenantId(),
            "run", runId, "size", size + 1));
        String snapshot = Instant.now().toString();
        String after = "";
        if (input.containsKey("cursor")) {
            String[] cursor = cursors.decode(input.get("cursor"), fingerprint);
            snapshot = cursor[4];
            p.put("last", cursor[3]);
            after = " AND sample_id>:last";
        }
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT sample_id AS id,sample_id AS sampleId,"
            + "task_id AS taskId,passed,method,created_at AS createdAt FROM evaluation_sample "
            + "WHERE tenant_id=:tenant AND run_id=:run" + after + " ORDER BY sample_id LIMIT :size", p);
        String next = null;
        if (rows.size() > size) {
            rows = rows.subList(0, size);
            next = cursors.encode(fingerprint, snapshot, rows.get(rows.size() - 1).get("id").toString(), snapshot);
        }
        return ObservationViews.page(rows, next, snapshot);
    }

    /** 不同用途、币种、价格版本分组，缺用量或价格的调用保持费用未知。 */
    public Map<String, Object> usage(ObservationAdmin admin, Map<String, String> input) {
        ObservationRange range = new ObservationRange(input);
        Map<String, Object> p = range.parameters(admin.getTenantId());
        String purpose = input.getOrDefault("purpose", "ALL");
        if (!Set.of("ALL", "MAIN_LOOP", "CONTEXT_SUMMARY", "CONVERSATION_TITLE", "EVALUATION", "LEGACY_UNKNOWN")
            .contains(purpose)) {
            throw ObservationException.invalid("不支持的模型用途");
        }
        p.put("purpose", purpose);
        String where = "m.tenant_id=:tenant AND m.started_at>=:from AND m.started_at<:to "
            + "AND ((:purpose='ALL' AND m.purpose<>'EVALUATION') OR m.purpose=:purpose) "
            + "AND (:mode='ALL' OR m.mode_snapshot=:mode)";
        for (String field : List.of("provider", "model")) {
            if (input.containsKey(field)) {
                if (input.get(field).length() > 128) {
                    throw ObservationException.invalid("模型筛选过长");
                }
                p.put(field, input.get(field));
                where += " AND m." + field + "=:" + field;
            }
        }
        return usageResult(jdbc.queryForList(usageSql(where), p));
    }

    /** 计费用量只关联不可覆盖的首次价格快照，禁止动态重算旧账。 */
    private String usageSql(String where) {
        return "SELECT m.purpose,m.provider,m.model,p.currency,p.price_version AS priceVersion,COUNT(*) AS callCount,"
            + "SUM(m.prompt_tokens) AS promptTokens,SUM(m.completion_tokens) AS completionTokens,"
            + "SUM(m.usage_source<>'PROVIDER' OR m.prompt_tokens IS NULL OR m.completion_tokens IS NULL) "
            + "AS unknownUsageCount,SUM(p.call_id IS NULL OR p.state<>'PRICED') AS unknownPriceCount,"
            + "SUM(CASE WHEN p.state='PRICED' AND m.usage_source='PROVIDER' THEN "
            + "(m.prompt_tokens*p.input_price+m.completion_tokens*p.output_price)/p.token_unit END) AS knownCost "
            + "FROM observation_model_view m LEFT JOIN agent_task t ON t.id=m.task_id "
            + "LEFT JOIN model_call_price_snapshot p ON p.call_id=m.call_id WHERE " + where
            + " GROUP BY m.purpose,m.provider,m.model,p.currency,p.price_version "
            + "ORDER BY m.purpose,m.provider,m.model,p.currency,p.price_version LIMIT 201";
    }

    /** 按分组汇总缺失数量，不把未知价格或用量变成零费用。 */
    private Map<String, Object> usageResult(List<Map<String, Object>> rows) {
        if (rows.size() > 200) {
            throw ObservationException.invalid("模型分组过多，请收窄时间或模型范围");
        }
        long unknownUsage = 0;
        long unknownPrice = 0;
        for (Map<String, Object> row : rows) {
            long usageMissing = ((Number) row.get("unknownUsageCount")).longValue();
            long priceMissing = ((Number) row.get("unknownPriceCount")).longValue();
            row.put("state", usageMissing > 0 || priceMissing > 0 ? "PARTIAL" : "OK");
            unknownUsage += usageMissing;
            unknownPrice += priceMissing;
        }
        return Map.of("asOf", Instant.now().toString(), "groups", rows,
            "unknownUsageCount", unknownUsage, "unknownPriceCount", unknownPrice,
            "source", Map.of("source", "MODEL_DB", "state", rows.isEmpty() ? "NO_DATA" : "OK"));
    }
}
