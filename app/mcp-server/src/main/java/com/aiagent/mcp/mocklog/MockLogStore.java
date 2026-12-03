package com.aiagent.mcp.mocklog;

import com.aiagent.mcp.config.properties.MockLogProperties;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 从独立只读索引库查询已有高密度日志，分页结果才进入 Java 内存。 */
@Component
@ConditionalOnProperty(prefix = "app.mock-log", name = "enabled", havingValue = "true")
public class MockLogStore implements AutoCloseable {

    private static final DateTimeFormatter LOG_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Pattern CLAUSE = Pattern.compile("^([\\w.]+)\\s*(=|~)\\s*(.+)$");
    private static final Pattern RELATIVE_TIME = Pattern.compile("now-(\\d+)([mhd])");
    private static final Map<String, String> COLUMNS = Map.ofEntries(
        Map.entry("appid", "app_id"), Map.entry("trace_id", "trace_id"), Map.entry("traceId", "trace_id"),
        Map.entry("log.level", "log_level"), Map.entry("log.msg", "log_message"),
        Map.entry("path", "log_path"), Map.entry("caller", "caller"), Map.entry("zone", "zone"),
        Map.entry("host.deploy_env", "environment"), Map.entry("host.name", "host_name"),
        Map.entry("host.ip", "host_ip"), Map.entry("color", "color"), Map.entry("mid", "user_id"),
        Map.entry("parameters", "parameters"), Map.entry("code", "result_code"),
        Map.entry("request_id", "request_id"), Map.entry("span_id", "span_id"), Map.entry("cost_ms", "cost_ms"));

    private final MockLogProperties properties;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final HikariDataSource dataSource;
    private final ThreadPoolExecutor executor;
    private final Timer queueTimer;
    private final Timer executionTimer;
    private final Counter expiredCounter;
    private final long datasetEndEpoch;

    /** 1、校验已有文件；2、以只读方式打开独立连接池；3、创建有界查询池；4、读取快照时间锚点。 */
    public MockLogStore(MockLogProperties properties, ObjectMapper mapper, Clock clock, MeterRegistry registry) {
        properties.validate();
        if (!Files.isRegularFile(Path.of(properties.getDatabasePath() + ".mv.db"))) {
            throw new IllegalArgumentException("Mock 日志索引库不存在，请先离线准备数据");
        }
        this.properties = properties;
        this.mapper = mapper;
        this.clock = clock;
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:file:" + properties.getDatabasePath()
            + ";IFEXISTS=TRUE;ACCESS_MODE_DATA=r;DB_CLOSE_ON_EXIT=FALSE");
        config.setUsername("sa");
        config.setPassword("");
        config.setPoolName("mcp-mock-log");
        config.setMaximumPoolSize(properties.getWorkerCount());
        config.setMinimumIdle(1);
        config.setConnectionTimeout(properties.getOperationTimeout().toMillis());
        this.dataSource = new HikariDataSource(config);
        try (Connection connection = dataSource.getConnection();
            PreparedStatement statement = connection.prepareStatement(
                "SELECT meta_value FROM dataset_metadata WHERE meta_key = 'dataset_end_epoch'")) {
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new IllegalStateException("Mock 日志索引库缺少时间锚点");
                }
                datasetEndEpoch = Long.parseLong(result.getString(1));
            }
        } catch (SQLException | RuntimeException exception) {
            dataSource.close();
            throw new IllegalStateException("Mock 日志索引库初始化失败", exception);
        }
        this.queueTimer = registry.timer("app.mcp.mock.log.queue.wait");
        this.executionTimer = registry.timer("app.mcp.mock.log.execution");
        this.expiredCounter = registry.counter("app.mcp.mock.log.queue.expired");
        Counter rejected = registry.counter("app.mcp.mock.log.rejected");
        AtomicInteger sequence = new AtomicInteger();
        this.executor = new ThreadPoolExecutor(properties.getWorkerCount(), properties.getWorkerCount(), 0L,
            TimeUnit.MILLISECONDS, properties.getQueueCapacity() == 0 ? new SynchronousQueue<>()
            : new ArrayBlockingQueue<>(properties.getQueueCapacity()),
            task -> new Thread(task, "mcp-mock-log-query-" + sequence.incrementAndGet()), (task, pool) -> {
                rejected.increment();
                throw new RejectedExecutionException("Mock 日志查询资源繁忙");
            });
        Gauge.builder("app.mcp.mock.log.active", executor, ThreadPoolExecutor::getActiveCount).register(registry);
        Gauge.builder("app.mcp.mock.log.queue.size", executor, pool -> pool.getQueue().size()).register(registry);
    }

    /** 按索引范围计数、过滤并返回指定页，不读取整库后再分页。 */
    public JsonNode queryLogs(String query, String appId, String fromTime, String toTime, String env,
        int page, int pageSize) {
        return queryPage(query, appId, fromTime, toTime, env, page, pageSize, false);
    }

    /** 在数据库中对 trace_id 去重后分页，避免向 JVM 回传全部匹配日志。 */
    public JsonNode queryTraceIds(String query, String appId, String fromTime, String toTime, String env,
        int page, int pageSize) {
        return queryPage(query, appId, fromTime, toTime, env, page, pageSize, true);
    }

    /** 1、按 Trace 索引查询；2、限制返回行数；3、保留完整 Trace 或明确失败，禁止静默截断证据。 */
    public List<ObjectNode> traceLogs(String traceId) {
        return execute(() -> {
            long shift = timeShift();
            try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = statement(connection,
                    "SELECT occurred_at, payload FROM mock_logs WHERE trace_id = ? ORDER BY occurred_at, log_id LIMIT ?",
                    List.of(traceId, properties.getMaxTraceLogs() + 1))) {
                List<ObjectNode> logs = new ArrayList<>();
                try (ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        logs.add(logNode(result, shift));
                    }
                }
                if (logs.size() > properties.getMaxTraceLogs()) {
                    throw new IllegalStateException("Trace 日志超过返回上限，请先缩小查询范围");
                }
                return List.copyOf(logs);
            } catch (SQLException exception) {
                throw new IllegalStateException("Mock Trace 查询失败", exception);
            }
        });
    }

    /** 分页步骤：1、校验输入并绑定参数；2、数据库统计；3、数据库分页；4、转换当前快照时间。 */
    private JsonNode queryPage(String query, String appId, String fromTime, String toTime, String env,
        int page, int pageSize, boolean distinctTrace) {
        if (page < 1 || pageSize < 1 || pageSize > 200) {
            throw new IllegalArgumentException("日志分页范围无效");
        }
        long now = clock.instant().getEpochSecond();
        long shift = timeShift();
        long start = parseTime(fromTime, now) - shift;
        long end = parseTime(toTime, now) - shift;
        if (end < start || end - start > 6 * 3600) {
            throw new IllegalArgumentException("日志查询时间范围必须在六小时以内");
        }
        List<Object> parameters = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE occurred_at BETWEEN ? AND ?");
        parameters.add(start);
        parameters.add(end);
        addEquality(where, parameters, "app_id", appId);
        addEquality(where, parameters, "environment", env);
        addClauses(where, parameters, query);
        return execute(() -> {
            try (Connection connection = dataSource.getConnection()) {
                long total;
                String count = distinctTrace ? "COUNT(DISTINCT trace_id)" : "COUNT(*)";
                try (PreparedStatement statement = statement(connection,
                    "SELECT " + count + " FROM mock_logs" + where, parameters);
                    ResultSet result = statement.executeQuery()) {
                    result.next();
                    total = result.getLong(1);
                }
                String select = distinctTrace
                    ? "SELECT trace_id, MAX(occurred_at) AS last_at FROM mock_logs" + where
                        + " GROUP BY trace_id ORDER BY last_at DESC, trace_id LIMIT ? OFFSET ?"
                    : "SELECT occurred_at, payload FROM mock_logs" + where
                        + " ORDER BY occurred_at DESC, log_id DESC LIMIT ? OFFSET ?";
                List<Object> paged = new ArrayList<>(parameters);
                paged.add(pageSize);
                paged.add(((long) page - 1) * pageSize);
                ArrayNode logs = mapper.createArrayNode();
                try (PreparedStatement statement = statement(connection, select, paged);
                    ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        if (distinctTrace) {
                            logs.addObject().put("log.trace_id", result.getString("trace_id"));
                        } else {
                            logs.add(logNode(result, shift));
                        }
                    }
                }
                ObjectNode data = mapper.createObjectNode();
                data.put("total", total).put("page", page).put("pageSize", pageSize).set("logs", logs);
                return mapper.createObjectNode().put("code", 0).put("message", "success").set("data", data);
            } catch (SQLException exception) {
                throw new IllegalStateException("Mock 日志分页查询失败", exception);
            }
        });
    }

    /** 只允许固定字段和参数化条件，禁止用户输入拼入 SQL 标识符或字符串字面值。 */
    private void addClauses(StringBuilder where, List<Object> parameters, String query) {
        if (query == null || query.isBlank()) {
            return;
        }
        if (query.length() > 2000) {
            throw new IllegalArgumentException("日志查询条件过长");
        }
        for (String text : query.split("(?i)\\s+and\\s+")) {
            Matcher matcher = CLAUSE.matcher(text.trim());
            if (!matcher.matches() || !COLUMNS.containsKey(matcher.group(1))) {
                throw new IllegalArgumentException("不支持的日志查询条件: " + text);
            }
            String value = matcher.group(3).trim();
            if (value.length() >= 2 && ((value.startsWith("'") && value.endsWith("'"))
                || (value.startsWith("\"") && value.endsWith("\"")))) {
                value = value.substring(1, value.length() - 1);
            }
            String column = COLUMNS.get(matcher.group(1));
            if ("~".equals(matcher.group(2))) {
                Pattern.compile(value, Pattern.CASE_INSENSITIVE);
                where.append(" AND REGEXP_LIKE(COALESCE(").append(column).append(", ''), ?, 'i')");
            } else {
                where.append(" AND COALESCE(").append(column).append(", '') = ?");
            }
            parameters.add(value);
        }
    }

    /** 对可选的应用和环境过滤使用绑定参数。 */
    private void addEquality(StringBuilder where, List<Object> parameters, String column, String value) {
        if (value != null && !value.isBlank()) {
            where.append(" AND ").append(column).append(" = ?");
            parameters.add(value);
        }
    }

    /** 创建有 SQL 超时的语句，并按顺序绑定所有参数。 */
    private PreparedStatement statement(Connection connection, String sql, List<Object> parameters)
        throws SQLException {
        PreparedStatement statement = connection.prepareStatement(sql);
        statement.setQueryTimeout(properties.getSqlTimeoutSeconds());
        for (int index = 0; index < parameters.size(); index++) {
            statement.setObject(index + 1, parameters.get(index));
        }
        return statement;
    }

    /** 仅解析当前页记录，统一 trace_id 字段与 UTC 显示时间。 */
    private ObjectNode logNode(ResultSet result, long shift) throws SQLException {
        ObjectNode log = (ObjectNode) mapper.readTree(result.getString("payload"));
        String trace = log.path("trace_id").asText(log.path("traceId").asText());
        log.remove("traceId");
        log.put("trace_id", trace);
        log.put("timestamp", LOG_TIME.format(LocalDateTime.ofInstant(
            Instant.ofEpochSecond(result.getLong("occurred_at") + shift), ZoneOffset.UTC)));
        return log;
    }

    /** 使用同一个分钟锚点整体平移查询窗口和返回时间，库文件始终保持只读。 */
    private long timeShift() {
        return properties.isMovingTimeEnabled() ? clock.instant().getEpochSecond() / 60 * 60 - datasetEndEpoch : 0;
    }

    /** 相对时间基于当前时钟，绝对工具时间遵循现有 UTC 协议。 */
    private long parseTime(String value, long now) {
        if ("now".equals(value)) {
            return now;
        }
        Matcher matcher = RELATIVE_TIME.matcher(value);
        if (matcher.matches()) {
            long multiplier = switch (matcher.group(2)) {
                case "m" -> 60;
                case "h" -> 3600;
                default -> 86400;
            };
            return Math.subtractExact(now, Math.multiplyExact(Long.parseLong(matcher.group(1)), multiplier));
        }
        return LocalDateTime.parse(value, LOG_TIME).toEpochSecond(ZoneOffset.UTC);
    }

    /** 独立查询池执行阻塞工作，排队、超时和拒绝都明确失败，不占用 Reactor 全局线程。 */
    private <T> T execute(Supplier<T> operation) {
        long submitted = System.nanoTime();
        Future<T> future = executor.submit(() -> {
            long wait = System.nanoTime() - submitted;
            queueTimer.record(wait, TimeUnit.NANOSECONDS);
            if (wait > properties.getMaxQueueWait().toNanos()) {
                expiredCounter.increment();
                throw new RejectedExecutionException("Mock 日志查询排队超时");
            }
            return executionTimer.record(operation::get);
        });
        try {
            return future.get(properties.getOperationTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Mock 日志查询已中断", exception);
        } catch (TimeoutException exception) {
            future.cancel(true);
            throw new IllegalStateException("Mock 日志查询超时", exception);
        } catch (ExecutionException exception) {
            if (exception.getCause() instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IllegalStateException("Mock 日志查询失败", exception.getCause());
        }
    }

    /** 先结束查询，再关闭独立只读连接池。 */
    @Override
    public void close() {
        executor.shutdownNow();
        try {
            executor.awaitTermination(properties.getOperationTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        } finally {
            dataSource.close();
        }
    }
}
