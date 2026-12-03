package com.aiagent.agent.observability.management;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/** 显式离线导入：核验来源、租户和全部样本后事务提交，重复源文件只返回既有导入结果。 */
public final class ObservationImportService {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    /** 装配本组件需要的可信配置与数据访问依赖。 */
    public ObservationImportService(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        transactions = new TransactionTemplate(manager);
    }

    /** 1、验证文件摘要；2、验证可信管理员；3、串行幂等导入；4、提交同事务审计。 */
    public String importFile(byte[] content, String hash, String type, String tenant, String username) {
        if (!List.of("EVALUATION", "PRICE").contains(type)) {
            throw new IllegalArgumentException("导入类型只能为 EVALUATION 或 PRICE");
        }
        try {
            ObservationImportFile file = new ObservationImportFile(content, hash, tenant);
            return transactions.execute(status -> importLocked(file, type, tenant, username));
        } catch (RuntimeException exception) {
            failureAudit(tenant, username, type, hash, exception);
            throw exception;
        }
    }

    /** 来源唯一键锁在同事务内预留，两个管理员并发导入同一文件也只创建一次事实。 */
    private String importLocked(ObservationImportFile file, String type, String tenant, String username) {
        long actor = administrator(tenant, username);
        jdbc.update("INSERT INTO observation_import(tenant_id,import_type,source_hash,target_id,created_at) "
            + "VALUES(?,?,?,'PENDING',?) ON DUPLICATE KEY UPDATE source_hash=VALUES(source_hash)",
            tenant, type, file.getHash(), Timestamp.from(Instant.now()));
        String existing = jdbc.queryForObject("SELECT target_id FROM observation_import "
            + "WHERE tenant_id=? AND import_type=? AND source_hash=? FOR UPDATE", String.class,
            tenant, type, file.getHash());
        if (!"PENDING".equals(existing)) {
            audit(actor, tenant, type, file.getHash(), "REUSED");
            return existing;
        }
        String target = "EVALUATION".equals(type) ? evaluation(file, tenant) : price(file);
        jdbc.update("UPDATE observation_import SET target_id=? WHERE tenant_id=? AND import_type=? AND source_hash=?",
            target, tenant, type, file.getHash());
        audit(actor, tenant, type, file.getHash(), "SUCCEEDED");
        return target;
    }

    /** 初始化账号的明确租户必须与命令、文件一致；锁账号让同一来源并发导入可串行去重。 */
    private long administrator(String tenant, String username) {
        List<Long> ids = jdbc.queryForList("SELECT id FROM admin_account WHERE username=? "
            + "AND tenant_id=? AND status='ACTIVE' FOR UPDATE", Long.class, username, tenant);
        if (ids.size() != 1) {
            throw new IllegalArgumentException("离线导入缺少有效的本租户管理员");
        }
        return ids.get(0);
    }

    /** 先核验全部样本归属，再创建运行，失败时不残留部分成功的评测记录。 */
    private String evaluation(ObservationImportFile file, String tenant) {
        JsonNode root = file.getRoot();
        ObservationImportFile.fields(root, "tenantId", "runId", "datasetVersion", "implementationHash", "samples");
        String run = uuid(ObservationImportFile.text(root, "runId", 36));
        String dataset = ObservationImportFile.text(root, "datasetVersion", 128);
        String implementation = ObservationImportFile.text(root, "implementationHash", 128);
        JsonNode samples = root.get("samples");
        ObservationImportFile.samples(samples);
        verifyTasks(samples, tenant);
        if (jdbc.queryForObject("SELECT COUNT(*) FROM evaluation_run WHERE id=?", Long.class, run) != 0) {
            throw new IllegalArgumentException("评测运行标识已存在，禁止覆盖不同来源的结果");
        }
        int passed = 0;
        for (JsonNode sample : samples) {
            passed += sample.get("passed").booleanValue() ? 1 : 0;
        }
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("INSERT INTO evaluation_run(id,tenant_id,dataset_version,implementation_hash,source_hash,"
            + "sample_count,passed_count,created_at) VALUES(?,?,?,?,?,?,?,?)", run, tenant, dataset,
            implementation, file.getHash(), samples.size(), passed, now);
        for (JsonNode sample : samples) {
            saveSample(run, tenant, sample, now);
        }
        return run;
    }

    /** 逐一核对可选任务的可信租户，拒绝跨租户评测关联。 */
    private void verifyTasks(JsonNode samples, String tenant) {
        for (JsonNode sample : samples) {
            String task = ObservationImportFile.optionalText(sample, "taskId", 64);
            if (task != null && jdbc.queryForObject("SELECT COUNT(*) FROM agent_task WHERE tenant_id=? AND id=?",
                Long.class, tenant, uuid(task)) != 1) {
                throw new IllegalArgumentException("评测关联任务不存在或不属于授权租户");
            }
        }
    }

    /** 仅保存样本标识、判定和方法，不保存原始问答。 */
    private void saveSample(String run, String tenant, JsonNode sample, Timestamp now) {
        jdbc.update("INSERT INTO evaluation_sample(run_id,tenant_id,sample_id,task_id,passed,method,created_at) "
            + "VALUES(?,?,?,?,?,?,?)", run, tenant, ObservationImportFile.text(sample, "sampleId", 128),
            ObservationImportFile.optionalText(sample, "taskId", 64), sample.get("passed").booleanValue(),
            ObservationImportFile.text(sample, "method", 32), now);
    }

    /** 价格按提供方和模型串行校验，防止两个并发导入都误判区间没有交集。 */
    private String price(ObservationImportFile file) {
        JsonNode root = file.getRoot();
        ObservationImportFile.fields(root, "tenantId", "provider", "model", "currency", "inputPrice",
            "outputPrice", "tokenUnit", "effectiveFrom", "effectiveTo", "version");
        String provider = ObservationImportFile.text(root, "provider", 128);
        String model = ObservationImportFile.text(root, "model", 128);
        String currency = ObservationImportFile.text(root, "currency", 8);
        String version = ObservationImportFile.text(root, "version", 64);
        if (!currency.matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("价格币种必须为三位大写代码");
        }
        Instant start = ObservationImportFile.time(root, "effectiveFrom", false);
        Instant end = ObservationImportFile.time(root, "effectiveTo", true);
        if (end != null && !start.isBefore(end)) {
            throw new IllegalArgumentException("价格失效时间必须晚于生效时间");
        }
        long unit = tokenUnit(root);
        java.math.BigDecimal input = ObservationImportFile.amount(root, "inputPrice");
        java.math.BigDecimal output = ObservationImportFile.amount(root, "outputPrice");
        priceLock(provider, model);
        verifyPrice(provider, model, version, start, end);
        jdbc.update("INSERT INTO model_price(provider,model,currency,input_price,output_price,token_unit,"
            + "effective_from,effective_to,version) VALUES(?,?,?,?,?,?,?,?,?)", provider, model, currency,
            input, output, unit, Timestamp.from(start), end == null ? null : Timestamp.from(end), version);
        Long id = jdbc.queryForObject("SELECT id FROM model_price WHERE provider=? AND model=? AND version=?",
            Long.class, provider, model, version);
        return id.toString();
    }

    /** 校验价格单位为正整数，避免除零和隐式精度转换。 */
    private long tokenUnit(JsonNode root) {
        JsonNode unit = root.get("tokenUnit");
        if (unit == null || !unit.isIntegralNumber() || !unit.canConvertToLong() || unit.longValue() <= 0) {
            throw new IllegalArgumentException("价格单位必须为正整数");
        }
        return unit.longValue();
    }

    /** 按提供方与模型加行锁，串行完成跨版本区间判断。 */
    private void priceLock(String provider, String model) {
        jdbc.update("INSERT INTO model_price_lock(provider,model) VALUES(?,?) "
            + "ON DUPLICATE KEY UPDATE model=VALUES(model)", provider, model);
        jdbc.queryForList("SELECT provider FROM model_price_lock WHERE provider=? AND model=? FOR UPDATE",
            provider, model);
    }

    /** 禁止覆盖已有版本和重叠区间，防止一个调用重复计费。 */
    private void verifyPrice(String provider, String model, String version, Instant start, Instant end) {
        if (!jdbc.queryForList("SELECT id FROM model_price WHERE provider=? AND model=? AND version=? FOR UPDATE",
            provider, model, version).isEmpty()) {
            throw new IllegalArgumentException("价格版本已存在，禁止原地改写");
        }
        String sql = "SELECT id FROM model_price WHERE provider=? AND model=? "
            + "AND (effective_to IS NULL OR effective_to>?)";
        List<Map<String, Object>> overlaps = end == null
            ? jdbc.queryForList(sql + " FOR UPDATE", provider, model, Timestamp.from(start))
            : jdbc.queryForList(sql + " AND effective_from<? FOR UPDATE", provider, model,
                Timestamp.from(start), Timestamp.from(end));
        if (!overlaps.isEmpty()) {
            throw new IllegalArgumentException("价格生效区间重叠，必须先给出不重叠的新版本");
        }
    }

    /** 要求完整规范标识，避免同一对象存在多种文本表达。 */
    private String uuid(String value) {
        String normalized = UUID.fromString(value).toString();
        if (!normalized.equals(value.toLowerCase(java.util.Locale.ROOT))) {
            throw new IllegalArgumentException("运行或任务标识必须为完整 UUID");
        }
        return normalized;
    }

    /** 与导入事实在同一事务追加审计，只记录来源摘要。 */
    private void audit(long actor, String tenant, String type, String hash, String result) {
        jdbc.update("INSERT INTO admin_audit(id,account_id,tenant_id,action,target_hash,result,created_at) "
            + "VALUES(?,?,?,?,?,?,?)", UUID.randomUUID().toString(), actor, tenant,
            "IMPORT_" + type, ObservationCrypto.hash(hash), result, Timestamp.from(Instant.now()));
    }

    /** 导入事实回滚后单独保留拒绝审计，审计不可用仍返回失败，不改变原错误含义。 */
    private void failureAudit(String tenant, String username, String type, String hash, RuntimeException failure) {
        try {
            List<Long> actors = jdbc.queryForList("SELECT id FROM admin_account WHERE username=? AND tenant_id=? "
                + "AND status='ACTIVE'", Long.class, username, tenant);
            if (actors.size() == 1) {
                audit(actors.get(0), tenant, type, hash, "DENIED");
            }
        } catch (RuntimeException auditFailure) {
            failure.addSuppressed(auditFailure);
        }
    }
}
