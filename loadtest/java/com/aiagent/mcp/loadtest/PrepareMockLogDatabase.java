package com.aiagent.mcp.loadtest;

import com.aiagent.mcp.client.DevopsMockDataService;
import com.aiagent.mcp.config.properties.MockLogProperties;
import com.aiagent.mcp.mocklog.MockLogStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 离线导入既有日志，并通过 Java MCP 数据与工具入口验证独立只读索引库。 */
public final class PrepareMockLogDatabase {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final List<String> FIELDS = List.of("appid", "host.deploy_env", "trace_id", "log.level",
        "log.msg", "path", "caller", "zone", "host.name", "host.ip", "color", "mid", "parameters", "code",
        "request_id", "span_id", "cost_ms");
    private static final String INSERT = "INSERT INTO mock_logs (occurred_at, app_id, environment, trace_id,"
        + " log_level, log_message, log_path, caller, zone, host_name, host_ip, color, user_id, parameters,"
        + " result_code, request_id, span_id, cost_ms, payload) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";

    private PrepareMockLogDatabase() {
    }

    /** 必须显式指定导出目录与新库路径，不启动 Spring 服务或调用模型。 */
    public static void main(String[] args) throws Exception {
        Map<String, String> options = new LinkedHashMap<>();
        for (int index = 0; index < args.length; index += 2) {
            options.put(args[index], args[index + 1]);
        }
        Path input = Path.of(required(options, "--input")).toAbsolutePath();
        Path database = Path.of(required(options, "--database")).toAbsolutePath();
        if (Files.exists(Path.of(database + ".mv.db"))) {
            throw new IllegalArgumentException("目标数据库已存在，拒绝覆盖");
        }
        JsonNode export = MAPPER.readTree(Files.readString(input.resolve("export.json")));
        Instant anchor = Instant.now().truncatedTo(ChronoUnit.MINUTES);
        Clock clock = Clock.fixed(anchor, ZoneOffset.UTC);
        long originalEnd = export.path("source_end_epoch").asLong();
        long shift = anchor.getEpochSecond() - originalEnd;
        Files.createDirectories(database.getParent());
        long imported;
        long added;
        try (Connection connection = DriverManager.getConnection("jdbc:h2:file:" + database, "sa", "")) {
            createSchema(connection);
            imported = importSource(connection, input.resolve("logs.jsonl"), export, shift);
            added = addCurrentScenarios(connection, clock);
            createIndexes(connection);
            saveMetadata(connection, anchor, imported, added, export.path("logs_sha256").asText());
            connection.createStatement().execute("ANALYZE");
        }
        Map<String, Object> report = verify(database, clock, imported + added);
        report.put("source_logs", imported);
        report.put("added_current_scenario_logs", added);
        report.put("database_path", database.toString());
        report.put("dataset_anchor_utc", anchor.toString());
        report.put("source_logs_sha256", export.path("logs_sha256").asText());
        Files.writeString(Path.of(database + ".verification.json"),
            MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(report) + "\n");
        System.out.println(MAPPER.writeValueAsString(report));
    }

    /** 建表只作用于显式的新文件，业务数据库不参与此过程。 */
    private static void createSchema(Connection connection) throws Exception {
        try (var resource = PrepareMockLogDatabase.class.getResourceAsStream("/mock/log-database-schema.sql")) {
            if (resource == null) {
                throw new IllegalStateException("日志数据表结构资源不存在");
            }
            String schema = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
            try (Statement statement = connection.createStatement()) {
                for (String sql : schema.split(";")) {
                    if (!sql.isBlank()) {
                        statement.execute(sql);
                    }
                }
            }
        }
    }

    /** 逐行校验导出摘要并分批落盘，不把六十万行保存在 JVM 集合。 */
    private static long importSource(Connection connection, Path input, JsonNode export, long shift) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long count = 0;
        connection.setAutoCommit(false);
        try (BufferedReader reader = Files.newBufferedReader(input, StandardCharsets.UTF_8);
            PreparedStatement insert = connection.prepareStatement(INSERT)) {
            String line;
            while ((line = reader.readLine()) != null) {
                digest.update((line + "\n").getBytes(StandardCharsets.UTF_8));
                JsonNode row = MAPPER.readTree(line);
                bind(insert, row.path("epoch_seconds").asLong() + shift, row.path("log"));
                insert.addBatch();
                count++;
                if (count % 2000 == 0) {
                    insert.executeBatch();
                    connection.commit();
                }
            }
            insert.executeBatch();
            connection.commit();
        }
        connection.setAutoCommit(true);
        if (count != export.path("source_log_count").asLong()
            || !HexFormat.of().formatHex(digest.digest()).equals(export.path("logs_sha256").asText())) {
            throw new IllegalStateException("导出日志数量或摘要不一致，目标库不能使用");
        }
        return count;
    }

    /** 补入原库不存在的当前 Trace，保留原有六十万条日志，不重复追加已存在 Trace。 */
    private static long addCurrentScenarios(Connection connection, Clock clock) throws Exception {
        DevopsMockDataService templates = new DevopsMockDataService(MAPPER, clock);
        JsonNode logs = templates.queryLogs("", "", "now-2h", "now", "", 1, Integer.MAX_VALUE)
            .path("data").path("logs");
        Map<String, Boolean> knownTraces = new LinkedHashMap<>();
        long added = 0;
        try (PreparedStatement exists = connection.prepareStatement(
            "SELECT 1 FROM mock_logs WHERE trace_id = ? LIMIT 1");
            PreparedStatement insert = connection.prepareStatement(INSERT)) {
            // 临时索引用于补充场景存在性检查，避免对每个 Trace 全表扫描。
            connection.createStatement().execute("CREATE INDEX mock_logs_trace ON mock_logs(trace_id, occurred_at)");
            for (JsonNode log : logs) {
                String trace = log.path("trace_id").asText();
                Boolean known = knownTraces.get(trace);
                if (known == null) {
                    exists.setString(1, trace);
                    try (ResultSet result = exists.executeQuery()) {
                        known = result.next();
                    }
                    knownTraces.put(trace, known);
                }
                if (!known) {
                    long epoch = java.time.LocalDateTime.parse(log.path("timestamp").asText(),
                        java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
                        .toEpochSecond(ZoneOffset.UTC);
                    bind(insert, epoch, log);
                    insert.executeUpdate();
                    added++;
                }
            }
        }
        return added;
    }

    /** 原始 JSON 保留在 CLOB；常用过滤字段独立列化，按参数查询。 */
    private static void bind(PreparedStatement statement, long epoch, JsonNode log) throws Exception {
        statement.setLong(1, epoch);
        for (int index = 0; index < FIELDS.size(); index++) {
            String field = FIELDS.get(index);
            String value = "trace_id".equals(field)
                ? log.path("trace_id").asText(log.path("traceId").asText()) : log.path(field).asText("");
            statement.setString(index + 2, value);
        }
        statement.setString(19, MAPPER.writeValueAsString(log));
    }

    /** 建立时间范围与 Trace 索引，记录实际查询计划供验收。 */
    private static void createIndexes(Connection connection) throws Exception {
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE INDEX mock_logs_app_time ON mock_logs(environment, app_id, occurred_at DESC)");
            statement.execute("CREATE INDEX mock_logs_level_time"
                + " ON mock_logs(environment, app_id, log_level, occurred_at DESC)");
        }
    }

    /** 保存导入版本和 UTC 锚点，运行时只读这些字段，不重新生成数据。 */
    private static void saveMetadata(Connection connection, Instant anchor, long imported, long added,
        String digest) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO dataset_metadata VALUES (?,?)")) {
            for (Map.Entry<String, String> item : Map.of("dataset_end_epoch", "" + anchor.getEpochSecond(),
                "source_logs", "" + imported, "added_logs", "" + added, "source_sha256", digest).entrySet()) {
                statement.setString(1, item.getKey());
                statement.setString(2, item.getValue());
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    /** 在真实索引库上验证总量、分页、索引计划、时间平移与当前代码场景。 */
    private static Map<String, Object> verify(Path database, Clock clock, long expectedCount) throws Exception {
        MockLogProperties properties = new MockLogProperties();
        properties.setEnabled(true);
        properties.setDatabasePath(database.toString());
        properties.setOperationTimeout(java.time.Duration.ofSeconds(30));
        properties.setSqlTimeoutSeconds(20);
        Map<String, Object> report = new LinkedHashMap<>();
        try (MockLogStore store = new MockLogStore(properties, MAPPER, clock, new SimpleMeterRegistry())) {
            DevopsMockDataService service = new DevopsMockDataService(MAPPER, clock);
            service.setMockLogStore(store);
            JsonNode page = service.queryLogs("", "", "now-2h", "now", "", 1, 20);
            if (page.path("data").path("total").asLong() != expectedCount
                || page.path("data").path("logs").size() != 20) {
                throw new IllegalStateException("高密度日志数量或分页校验失败");
            }
            String trace = "839dd2f5-3882-42e4-41cb-911ba7e7bfcd";
            JsonNode traceLogs = service.queryTraceLogs(trace, List.of(), null);
            if (!traceLogs.toString().contains("baseline view assembler failed after release")) {
                throw new IllegalStateException("当前代码排障 Trace 没有接入高密度数据源");
            }
            JsonNode filtered = service.queryLogs("log.level = 'ERROR' and log.msg ~ 'assembler'",
                "open.bangumi.view-gateway", "now-15m", "now", "uat", 1, 20);
            if (filtered.path("data").path("total").asLong() < 1) {
                throw new IllegalStateException("时间、字段和正则组合查询校验失败");
            }
            report.put("total_logs", expectedCount);
            report.put("page_size", 20);
            report.put("current_code_trace_logs", traceLogs.path("data").path("logs").size());
            report.put("indexed_queries_verified", true);
            report.put("tool_http_verified", false);
        }
        try (Connection connection = DriverManager.getConnection("jdbc:h2:file:" + database
            + ";IFEXISTS=TRUE;ACCESS_MODE_DATA=r;DB_CLOSE_ON_EXIT=FALSE", "sa", "");
            Statement statement = connection.createStatement();
            ResultSet result = statement.executeQuery("EXPLAIN SELECT payload FROM mock_logs WHERE trace_id = '"
                + "839dd2f5-3882-42e4-41cb-911ba7e7bfcd' ORDER BY occurred_at")) {
            result.next();
            String plan = result.getString(1);
            if (!plan.contains("MOCK_LOGS_TRACE")) {
                throw new IllegalStateException("Trace 查询未使用预期索引");
            }
            report.put("trace_query_plan", plan);
        }
        report.put("verification", "PASS");
        return report;
    }

    /** 缺少必填参数时直接失败，禁止猜测用户数据库或输出路径。 */
    private static String required(Map<String, String> options, String key) {
        String value = options.get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("缺少参数 " + key);
        }
        return value;
    }
}
