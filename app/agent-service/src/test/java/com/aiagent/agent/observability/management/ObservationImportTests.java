package com.aiagent.agent.observability.management;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/** 验证真实事务去重、来源和租户拒绝、价格区间及首次计费快照，不依赖外部模型。 */
class ObservationImportTests {
    private static final String TASK = "e6573760-8b31-4f7a-9c2c-5a6afd1ecf9e";
    private static final String RUN = "51e8564c-13fd-4f8f-8623-f1cb207d14cb";
    private JdbcTemplate jdbc;
    private ObservationImportService imports;
    private ObservationPriceService prices;

    @BeforeEach
    void prepareIndependentDatabase() {
        DriverManagerDataSource source = new DriverManagerDataSource("jdbc:h2:mem:observation-import-"
            + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE", "sa", "");
        jdbc = new JdbcTemplate(source);
        for (String sql : baseSchema()) {
            jdbc.execute(sql);
        }
        new ResourceDatabasePopulator(new ClassPathResource("db/agent-service-v15-observation-import.sql"))
            .execute(source);
        DataSourceTransactionManager manager = new DataSourceTransactionManager(source);
        imports = new ObservationImportService(jdbc, manager);
        prices = new ObservationPriceService(jdbc, manager);
        jdbc.update("INSERT INTO admin_account VALUES(1,'observer','tenant-1','ACTIVE')");
        jdbc.update("INSERT INTO agent_task VALUES(?,'tenant-1')", TASK);
    }

    @Test
    void evaluationImportIsIdempotentAndKeepsOnlyMetadata() throws Exception {
        String input = evaluation("tenant-1", TASK, "case-1");
        assertThat(importText(input, "EVALUATION")).isEqualTo(RUN);
        assertThat(importText(input, "EVALUATION")).isEqualTo(RUN);
        assertThat(count("evaluation_run")).isEqualTo(1);
        assertThat(count("evaluation_sample")).isEqualTo(1);
        assertThat(count("observation_import")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT sample_count FROM evaluation_run", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit WHERE result='REUSED'", Integer.class))
            .isEqualTo(1);
    }

    @Test
    void sourceMismatchAndAnotherTenantCannotImport() {
        byte[] input = evaluation("tenant-1", TASK, "case-1").getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> imports.importFile(input, "0".repeat(64), "EVALUATION", "tenant-1", "observer"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("SHA-256");
        assertThatThrownBy(() -> importText(evaluation("tenant-2", TASK, "case-1"), "EVALUATION"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("租户");
        assertThat(count("evaluation_run")).isZero();
        assertThat(count("observation_import")).isZero();
    }

    @Test
    void foreignTaskAndDuplicateSampleRollBackWholeRun() {
        String foreign = "be133f4d-934f-4fa3-95bf-fe62211518a3";
        jdbc.update("INSERT INTO agent_task VALUES(?,'tenant-2')", foreign);
        assertThatThrownBy(() -> importText(evaluation("tenant-1", foreign, "case-1"), "EVALUATION"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("授权租户");
        String sample = "{\"sampleId\":\"duplicate\",\"passed\":true,\"method\":\"RULE\"}";
        String duplicate = "{\"tenantId\":\"tenant-1\",\"runId\":\"" + RUN
            + "\",\"datasetVersion\":\"v1\",\"implementationHash\":\"version-1\",\"samples\":["
            + sample + "," + sample + "]}";
        assertThatThrownBy(() -> importText(duplicate, "EVALUATION"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("重复样本");
        assertThat(count("evaluation_run")).isZero();
        assertThat(count("evaluation_sample")).isZero();
        assertThat(count("observation_import")).isZero();
    }

    @Test
    void unknownBodyFieldsAndChangedRunAreRejected() throws Exception {
        String input = evaluation("tenant-1", TASK, "case-1");
        String body = input.replace("\"samples\":", "\"answer\":\"sensitive\",\"samples\":");
        assertThatThrownBy(() -> importText(body, "EVALUATION"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("未允许");
        importText(input, "EVALUATION");
        assertThatThrownBy(() -> importText(input.replace("case-1", "case-2"), "EVALUATION"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("禁止覆盖");
        assertThat(count("evaluation_sample")).isEqualTo(1);
    }

    @Test
    void overlappingAndMutatedPriceVersionsAreRejected() throws Exception {
        String input = price("v1", "2026-01-01T00:00:00Z", "2027-01-01T00:00:00Z");
        assertThat(importText(input, "PRICE")).isEqualTo(importText(input, "PRICE"));
        assertThatThrownBy(() -> importText(price("v2", "2026-06-01T00:00:00Z", null), "PRICE"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("重叠");
        assertThatThrownBy(() -> importText(price("v1", "2027-01-01T00:00:00Z", null), "PRICE"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("禁止原地");
        importText(price("v2", "2027-01-01T00:00:00Z", null), "PRICE");
        assertThat(count("model_price")).isEqualTo(2);
    }

    @Test
    void invalidPriceUnitAndNegativePriceNeverReachDatabase() {
        String input = price("v1", "2026-01-01T00:00:00Z", null);
        assertThatThrownBy(() -> importText(input.replace("\"tokenUnit\":1000", "\"tokenUnit\":0"), "PRICE"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("正整数");
        assertThatThrownBy(() -> importText(input.replace("\"inputPrice\":1", "\"inputPrice\":-1"), "PRICE"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("价格数值");
        assertThat(count("model_price")).isZero();
    }

    @Test
    void missingPriceIsFrozenEvenIfPriceArrivesLater() throws Exception {
        addCall("call-no-price");
        prices.recordPrice("call-no-price");
        importText(price("v1", "2026-01-01T00:00:00Z", null), "PRICE");
        prices.recordPrice("call-no-price");
        Map<String, Object> snapshot = jdbc.queryForMap("SELECT * FROM model_call_price_snapshot WHERE call_id=?",
            "call-no-price");
        assertThat(snapshot.get("state")).isEqualTo("NO_PRICE");
        assertThat(snapshot.get("price_id")).isNull();
        assertThat(count("model_call_price_snapshot")).isEqualTo(1);
    }

    @Test
    void pricedSnapshotCopiesImmutableNumbers() throws Exception {
        importText(price("v1", "2026-01-01T00:00:00Z", null), "PRICE");
        addCall("call-priced");
        prices.recordPrice("call-priced");
        jdbc.update("UPDATE model_price SET input_price=9");
        prices.recordPrice("call-priced");
        assertThat(jdbc.queryForObject("SELECT input_price FROM model_call_price_snapshot", java.math.BigDecimal.class))
            .isEqualByComparingTo("1");
        assertThat(jdbc.queryForObject("SELECT state FROM model_call_price_snapshot", String.class)).isEqualTo("PRICED");
    }

    /** 测试数据只有调用元数据，没有真实用户正文或凭据。 */
    private void addCall(String id) {
        jdbc.update("INSERT INTO model_call_observation VALUES(?,'test-provider','test-model',?)", id,
            Timestamp.from(Instant.parse("2026-11-14T00:00:00Z")));
    }

    /** 表名仅来自本测试固定常量，用真实行数验证事务去重与回滚。 */
    private long count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    private String importText(String input, String type) throws Exception {
        byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        return imports.importFile(bytes, hash, type, "tenant-1", "observer");
    }

    private String evaluation(String tenant, String task, String sample) {
        return "{\"tenantId\":\"" + tenant + "\",\"runId\":\"" + RUN
            + "\",\"datasetVersion\":\"v1\",\"implementationHash\":\"version-1\",\"samples\":[{\"sampleId\":\""
            + sample + "\",\"taskId\":\"" + task + "\",\"passed\":true,\"method\":\"RULE\"}]}";
    }

    private String price(String version, String start, String end) {
        return "{\"tenantId\":\"tenant-1\",\"provider\":\"test-provider\",\"model\":\"test-model\","
            + "\"currency\":\"CNY\",\"inputPrice\":1,\"outputPrice\":2,\"tokenUnit\":1000,"
            + "\"version\":\"" + version + "\",\"effectiveFrom\":\"" + start + "\",\"effectiveTo\":"
            + (end == null ? "null" : "\"" + end + "\"") + "}";
    }

    /** 旧结构使用最小真实字段，新结构直接执行待交付的增量迁移文件。 */
    private String[] baseSchema() {
        return new String[] {
            "CREATE TABLE admin_account(id BIGINT PRIMARY KEY,username VARCHAR(64),tenant_id VARCHAR(64),status VARCHAR(20))",
            "CREATE TABLE agent_task(id VARCHAR(36) PRIMARY KEY,tenant_id VARCHAR(64))",
            "CREATE TABLE admin_audit(id VARCHAR(36),account_id BIGINT,tenant_id VARCHAR(64),action VARCHAR(40),"
                + "target_hash CHAR(64),result VARCHAR(20),created_at TIMESTAMP)",
            "CREATE TABLE evaluation_run(id VARCHAR(36) PRIMARY KEY,tenant_id VARCHAR(64),dataset_version VARCHAR(128),"
                + "implementation_hash VARCHAR(128),source_hash CHAR(64),sample_count INT,passed_count INT,created_at TIMESTAMP)",
            "CREATE TABLE model_price(id BIGINT AUTO_INCREMENT PRIMARY KEY,provider VARCHAR(128),model VARCHAR(128),"
                + "currency VARCHAR(8),input_price DECIMAL(20,10),output_price DECIMAL(20,10),token_unit BIGINT,"
                + "effective_from TIMESTAMP,effective_to TIMESTAMP,version VARCHAR(64))",
            "CREATE TABLE model_call_observation(call_id VARCHAR(36) PRIMARY KEY,provider VARCHAR(128),"
                + "model VARCHAR(128),started_at TIMESTAMP)"
        };
    }
}
