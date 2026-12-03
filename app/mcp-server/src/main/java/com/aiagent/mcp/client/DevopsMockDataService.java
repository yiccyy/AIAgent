package com.aiagent.mcp.client;

import com.aiagent.mcp.mocklog.MockLogStore;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Python MockData 的 Java 运行时实现，默认提供可复现的本地排障结果。 */
@Component
public class DevopsMockDataService {

    private static final DateTimeFormatter LOG_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter MONI_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final Pattern QUERY_CLAUSE = Pattern.compile("^([\\w.]+)\\s*(=|~)\\s*(.+)$");
    private static final Pattern SOURCE_LOG = Pattern.compile(
        "^log\\.(info|warn|error)='(.*)' traceid='([^']+)'(?: dependency='([^']+)')?$");
    private static final Pattern MID_VALUE = Pattern.compile("(?:\\bmid|用户)\\s*[:=：]\\s*(\\d+)");
    private static final Pattern TRACE_MID = Pattern.compile("-m(\\d+)$");
    private static final String AUTH_DEPENDENCY = "ogv.player.authunite-service-ogv";
    private static final String PLAYER_SOURCE = "mock/player_rpc_logs.txt";
    private static final String PLAYAUTH_SOURCE = "mock/playauth_rpc_logs.txt";
    private static final List<ParameterPattern> PARAMETER_PATTERNS = List.of(
        new ParameterPattern("ep_id", Pattern.compile("\\b(?:epId|ep_id|episode_id)\\s*[=:：]\\s*\\[?(\\d+)")),
        new ParameterPattern("season_id", Pattern.compile("\\b(?:seasonId|season_id|sId)\\s*[=:：]\\s*\\[?(\\d+)")),
        new ParameterPattern("aid", Pattern.compile("\\baid\\s*[=:：]\\s*\\[?(\\d+)")),
        new ParameterPattern("cid", Pattern.compile("\\bcid\\s*[=:：]\\s*\\[?(\\d+)")),
        new ParameterPattern("qn", Pattern.compile("\\bqn\\s*[=:：]\\s*\\[?(\\d+)")),
        new ParameterPattern("build", Pattern.compile("\\bbuild\\s*[=:：]\\s*\\[?(\\d+)")),
        new ParameterPattern("case_id", Pattern.compile("\\bcase_id\\s*[=:：]\\s*([A-Za-z0-9-]+)")),
        new ParameterPattern("platform", Pattern.compile("\\bplatform\\s*[=:：]\\s*([A-Za-z0-9_-]+)")));
    private static final Set<String> ENVS = Set.of("uat", "pre", "prod");
    private static final Set<String> ZONES = Set.of("sh001", "sh004");

    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final JsonNode supportedApps;
    private final JsonNode rateLimitData;
    private final JsonNode redisClusterData;
    private final JsonNode redisClusterContent;
    private final JsonNode moniGrpcSeries;
    private final JsonNode moniHttpSeries;
    private final JsonNode paladinConfigs;
    private final Map<String, ArrayNode> scenarios;
    private MockLogStore mockLogStore;

    /** 可选接入独立高密度索引库；默认场景模板与生产平台客户端配置均保持原行为。 */
    @Autowired(required = false)
    public void setMockLogStore(MockLogStore mockLogStore) {
        this.mockLogStore = mockLogStore;
    }

    public DevopsMockDataService(ObjectMapper objectMapper) {
        this(objectMapper, Clock.systemUTC());
    }

    /** 生产运行时由统一 UTC 时钟驱动，测试仍可传入固定时钟复现相对时间场景。 */
    @Autowired
    public DevopsMockDataService(ObjectMapper objectMapper, Clock clock) {
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.supportedApps = read("mock/supported_apps.json");
        this.rateLimitData = read("mock/rate_limit_data.json");
        this.redisClusterData = read("mock/redis_cluster_data.json");
        this.redisClusterContent = read("mock/redis_cluster_content.json");
        this.moniGrpcSeries = read("mock/moni_grpc_series.json");
        this.moniHttpSeries = read("mock/moni_http_series.json");
        this.paladinConfigs = read("mock/paladin_configs.json");
        this.scenarios = readScenarios();
    }

    /** 查询与 Python EvaluationLogStore 兼容的日志响应，场景时间相对当前时间动态计算。 */
    public JsonNode queryLogs(String query, String appId, String fromTime, String toTime, String env,
        int page, int pageSize) {
        if (mockLogStore != null) {
            return mockLogStore.queryLogs(query, appId, fromTime, toTime, env, page, pageSize);
        }
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime start = parseMockTime(fromTime, now);
        LocalDateTime end = parseMockTime(toTime, now);
        List<ObjectNode> logs = materializedLogs().stream()
            .filter(log -> matchesLog(log, query, appId, env, start, end))
            .sorted(Comparator.comparing(log -> log.path("timestamp").asText(), Comparator.reverseOrder()))
            .toList();
        ArrayNode pageLogs = objectMapper.createArrayNode();
        logs.stream().skip((long) (page - 1) * pageSize).limit(pageSize).forEach(pageLogs::add);
        ObjectNode data = objectMapper.createObjectNode();
        data.put("total", logs.size());
        data.put("page", page);
        data.put("pageSize", pageSize);
        data.set("logs", pageLogs);
        return success(data);
    }

    /** 查询唯一 trace_id，保持 Python 按时间倒序和 log.trace_id 字段的返回格式。 */
    public JsonNode queryTraceIds(String query, String appId, String fromTime, String toTime, String env,
        int page, int pageSize) {
        if (mockLogStore != null) {
            return mockLogStore.queryTraceIds(query, appId, fromTime, toTime, env, page, pageSize);
        }
        JsonNode logResponse = queryLogs(query, appId, fromTime, toTime, env, 1, Integer.MAX_VALUE);
        ArrayNode traceIds = objectMapper.createArrayNode();
        Set<String> seen = new java.util.LinkedHashSet<>();
        for (JsonNode log : logResponse.path("data").path("logs")) {
            String traceId = log.path("trace_id").asText("");
            if (!traceId.isBlank() && seen.add(traceId)) {
                traceIds.addObject().put("log.trace_id", traceId);
            }
        }
        ObjectNode data = objectMapper.createObjectNode();
        data.put("total", traceIds.size());
        data.put("page", page);
        data.put("pageSize", pageSize);
        data.set("logs", slice(traceIds, page, pageSize));
        return success(data);
    }

    /** 根据 traceId 聚合应用和机房。 */
    public JsonNode queryTraceApps(String traceId) {
        ObjectNode appData = objectMapper.createObjectNode();
        for (ObjectNode log : traceLogs(traceId)) {
            ArrayNode zones = appData.withArray(log.path("appid").asText());
            String zone = log.path("zone").asText("sh001");
            if (!containsText(zones, zone)) {
                zones.add(zone);
            }
        }
        return traceEnvelope().set("data", objectMapper.createObjectNode().set("appData", appData));
    }

    /** 查询 trace 完整日志并按应用统计总日志数和错误数。 */
    public JsonNode queryTraceLogs(String traceId, List<String> appIds, String query) {
        Map<String, ObjectNode> counts = new LinkedHashMap<>();
        ArrayNode logs = objectMapper.createArrayNode();
        for (ObjectNode log : traceLogs(traceId)) {
            if (appIds != null && !appIds.isEmpty() && !appIds.contains(log.path("appid").asText())) {
                continue;
            }
            if (!matchesQuery(log, query)) {
                continue;
            }
            logs.add(log);
            ObjectNode count = counts.computeIfAbsent(log.path("appid").asText(), ignored -> {
                ObjectNode value = objectMapper.createObjectNode();
                value.put("logCount", 0);
                value.put("errorCount", 0);
                return value;
            });
            count.put("logCount", count.path("logCount").asInt() + 1);
            if ("ERROR".equals(log.path("log.level").asText())) {
                count.put("errorCount", count.path("errorCount").asInt() + 1);
            }
        }
        ObjectNode data = objectMapper.createObjectNode();
        data.set("logs", logs);
        ObjectNode countNode = objectMapper.createObjectNode();
        counts.forEach(countNode::set);
        data.set("appIdDataMap", countNode);
        return traceEnvelope().set("data", data);
    }

    /** 返回 Python MockData 中的限流规则，并按机房过滤。 */
    public JsonNode queryRateLimitRules(String appId, String zone) {
        if (!supportedApps.has(appId)) {
            return error(400, "app_id '" + appId + "' not found");
        }
        ArrayNode result = objectMapper.createArrayNode();
        JsonNode source = rateLimitData.path(appId);
        for (JsonNode rule : source) {
            if (zone.equals(rule.path("zone").asText())) {
                result.add(rule.deepCopy());
            }
        }
        return result;
    }

    /** 返回应用关联的 Redis 集群。 */
    public JsonNode queryRedisClusters(String appId) {
        if (!supportedApps.has(appId)) {
            return error(400, "app_id '" + appId + "' not found");
        }
        return redisClusterData.path(appId).deepCopy();
    }

    /** 执行 Python MockData 支持的 Redis 只读命令。 */
    public JsonNode queryRedisValue(int clusterId, String command, String redisKey) {
        if (!redisClusterContent.has(String.valueOf(clusterId))) {
            return error(0, "cluster_id " + clusterId + " not found or has no data");
        }
        if ("mget".equals(command)) {
            return text(redisMget(clusterId, redisKey));
        }
        if (Set.of("ping", "echo", "info", "config get", "select").contains(command)) {
            return text(redisMeta(command, redisKey));
        }
        JsonNode entry = redisClusterContent.path(String.valueOf(clusterId)).path(redisKey);
        return text(redisSingleValue(command, entry));
    }

    /** 返回 Python MockData 中的 Moni gRPC 指标结果。 */
    public JsonNode queryMoni(String startTime, String endTime, String appId, String env, String zone,
        String caller, String cluster, String methodInclude, String code, List<String> groupBy,
        String instanceName, int maxDataPoints) {
        return queryMetrics(moniGrpcSeries, "method", startTime, endTime, appId, env, zone, caller, cluster,
            methodInclude, code, groupBy, instanceName, maxDataPoints);
    }

    /** 返回 Python MockData 中的 Moni HTTP 指标结果。 */
    public JsonNode queryMoniHttp(String startTime, String endTime, String appId, String env, String zone,
        String caller, String cluster, String pathInclude, String code, List<String> groupBy,
        String instanceName, int maxDataPoints) {
        return queryMetrics(moniHttpSeries, "path", startTime, endTime, appId, env, zone, caller, cluster,
            pathInclude, code, groupBy, instanceName, maxDataPoints);
    }

    /** 返回与 Python EvaluationLogStore 相同语义的发布记录结果。 */
    public JsonNode queryReleaseHistory(String appId, String env, String color, String fromTime, String toTime) {
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MINUTES);
        LocalDateTime start = parseMockTime(fromTime, now);
        LocalDateTime end = parseMockTime(toTime, now);
        ArrayNode deployments = objectMapper.createArrayNode();
        if ("open.bangumi.view-gateway".equals(appId) && "uat".equals(env)) {
            deployments.add(deployment(appId, env, "qn", "2026.07.14-qn.8", "failed", "unhealthy",
            "容器启动后健康检查失败，染色实例数为 0", now.minusMinutes(5)));
            deployments.add(deployment(appId, env, "baseline", "2026.07.14-rc3", "succeeded", "healthy",
            "基准版本发布完成，但运行时请求触发组装空指针", now.minusMinutes(3)));
        }
        ArrayNode timeFiltered = objectMapper.createArrayNode();
        deployments.forEach(item -> {
            LocalDateTime releasedAt = LocalDateTime.parse(item.path("releasedAt").asText(), LOG_TIME);
            if (!releasedAt.isBefore(start) && !releasedAt.isAfter(end)) {
                timeFiltered.add(item);
            }
        });
        deployments = timeFiltered;
        if (!color.isBlank()) {
            ArrayNode filtered = objectMapper.createArrayNode();
            deployments.forEach(item -> {
                if (color.equals(item.path("color").asText())) {
                    filtered.add(item);
                }
            });
            deployments = filtered;
        }
        ObjectNode data = objectMapper.createObjectNode();
        data.set("deployments", deployments);
        return success(data);
    }

    /** 返回按环境和机房过滤后的 Paladin MockData。 */
    public JsonNode queryPaladinConfig(String appId, String env, String zone) {
        if (!supportedApps.has(appId)) {
            return error(400, "app_id '" + appId + "' not found");
        }
        ArrayNode result = objectMapper.createArrayNode();
        for (JsonNode config : paladinConfigs.path(appId)) {
            ObjectNode copy = (ObjectNode) config.deepCopy();
            ArrayNode items = objectMapper.createArrayNode();
            for (JsonNode item : config.path("master").path("items")) {
                if (containsText(item.path("data_label"), env) && containsText(item.path("data_label"), zone)) {
                    items.add(item.deepCopy());
                }
            }
            if (!items.isEmpty()) {
                copy.withObject("master").set("items", items);
                result.add(copy);
            }
        }
        ObjectNode response = traceEnvelope();
        response.set("data", result);
        return response;
    }

    private JsonNode queryMetrics(JsonNode source, String regexField, String startTime, String endTime,
        String appId, String env, String zone, String caller, String cluster, String regexValue,
        String code, List<String> groupBy, String instanceName, int maxDataPoints) {
        LocalDateTime start = LocalDateTime.parse(startTime, MONI_TIME);
        LocalDateTime end = LocalDateTime.parse(endTime, MONI_TIME);
        if (!end.isAfter(start)) {
            throw new IllegalArgumentException("end_time must be later than start_time");
        }
        List<JsonNode> filtered = new ArrayList<>();
        for (JsonNode series : source) {
            JsonNode metric = series.path("metric");
            if (!same(metric, "app", appId) || !same(metric, "env", env) || !same(metric, "zone", zone)
                || !same(metric, "caller", caller) || !same(metric, "cluster", cluster)
                || !same(metric, "code", code) || !same(metric, "instance_name", instanceName)) {
                continue;
            }
            if (regexValue != null && !regexValue.isBlank()
                && !matchesRegex(metric.path(regexField).asText(), regexValue)) {
                continue;
            }
            filtered.add(series);
        }
        List<JsonNode> aggregated = aggregateSeries(filtered, groupBy);
        return renderMetrics(aggregated, start, end, maxDataPoints);
    }

    private List<JsonNode> aggregateSeries(List<JsonNode> series, List<String> groupBy) {
        if (groupBy == null || groupBy.isEmpty()) {
            return series.stream().map(JsonNode::deepCopy).toList();
        }
        Map<String, ObjectNode> groups = new LinkedHashMap<>();
        for (JsonNode item : series) {
            JsonNode metric = item.path("metric");
            String key = groupBy.stream().map(field -> metric.path(field).asText(""))
                .reduce("", (a, b) -> a + "\u0000" + b);
            ObjectNode group = groups.computeIfAbsent(key, ignored -> newSeries(metric, groupBy));
            addValues(group.withArray("values"), item.path("values"));
        }
        return new ArrayList<>(groups.values());
    }

    private ObjectNode newSeries(JsonNode metric, List<String> groupBy) {
        ObjectNode series = objectMapper.createObjectNode();
        ObjectNode groupedMetric = objectMapper.createObjectNode();
        groupedMetric.put("__name__", metric.path("__name__").asText());
        groupBy.forEach(field -> groupedMetric.put(field, metric.path(field).asText("")));
        series.set("metric", groupedMetric);
        series.set("values", objectMapper.createArrayNode());
        return series;
    }

    private void addValues(ArrayNode target, JsonNode source) {
        for (int i = 0; i < source.size(); i++) {
            double value = source.get(i).asDouble();
            if (target.size() <= i) {
                target.add(round(value));
            } else {
                target.set(i, round(target.get(i).asDouble() + value));
            }
        }
    }

    private ObjectNode renderMetrics(List<JsonNode> series, LocalDateTime start, LocalDateTime end, int maxPoints) {
        ArrayNode result = objectMapper.createArrayNode();
        for (JsonNode item : series) {
            ArrayNode values = result.addObject().set("metric", item.path("metric")).withArray("values");
            int count = Math.min(item.path("values").size(), maxPoints);
            long step = count <= 1 ? 0 : Math.max((end.toEpochSecond(java.time.ZoneOffset.UTC)
                - start.toEpochSecond(java.time.ZoneOffset.UTC)) / (count - 1), 60);
            for (int i = 0; i < count; i++) {
                ObjectNode point = values.addObject();
                point.put("time", start.plusSeconds(step * i).format(MONI_TIME) + ":00Z");
                point.put("value", round(item.path("values").get(i).asDouble()));
            }
        }
        ObjectNode data = objectMapper.createObjectNode();
        data.put("resultType", "matrix");
        data.set("result", result);
        ObjectNode response = objectMapper.createObjectNode();
        response.put("status", "success");
        response.set("data", data);
        return response;
    }

    private List<ObjectNode> materializedLogs() {
        List<ObjectNode> result = new ArrayList<>();
        scenarios.values().forEach(logs -> logs.forEach(log -> result.add(materialize(log))));
        return result;
    }

    private List<ObjectNode> traceLogs(String traceId) {
        if (mockLogStore != null) {
            return mockLogStore.traceLogs(traceId);
        }
        return materializedLogs().stream().filter(log -> traceId.equals(log.path("trace_id").asText())).toList();
    }

    /** 将历史场景中的 traceId 统一为日志查询协议使用的 trace_id，避免查询和返回字段不一致。 */
    private ObjectNode materialize(JsonNode template) {
        ObjectNode log = (ObjectNode) template.deepCopy();
        String traceId = log.path("trace_id").asText(log.path("traceId").asText(""));
        log.remove("traceId");
        log.put("trace_id", traceId);
        int secondsAgo = log.path("secondsAgo").asInt();
        log.remove("secondsAgo");
        log.put("timestamp", LocalDateTime.now(clock).minusSeconds(secondsAgo).format(LOG_TIME));
        return log;
    }

    private boolean matchesLog(ObjectNode log, String query, String appId, String env, LocalDateTime start,
        LocalDateTime end) {
        if (!appId.isBlank() && !appId.equals(log.path("appid").asText())) {
            return false;
        }
        if (!env.isBlank() && !env.equals(log.path("host.deploy_env").asText())) {
            return false;
        }
        LocalDateTime timestamp = LocalDateTime.parse(log.path("timestamp").asText(), LOG_TIME);
        return !timestamp.isBefore(start) && !timestamp.isAfter(end) && matchesQuery(log, query);
    }

    private boolean matchesQuery(JsonNode log, String query) {
        if (query == null || query.isBlank()) {
            return true;
        }
        for (String clause : query.split("(?i)\\s+and\\s+")) {
            Matcher matcher = QUERY_CLAUSE.matcher(clause.trim());
            if (!matcher.matches()) {
                throw new IllegalArgumentException("查询条件格式不正确: " + clause);
            }
            String expected = trimQuotes(matcher.group(3).trim());
            String actual = log.path(matcher.group(1)).asText("");
            boolean matched = "=".equals(matcher.group(2)) ? actual.equals(expected)
                : Pattern.compile(expected, Pattern.CASE_INSENSITIVE).matcher(actual).find();
            if (!matched) {
                return false;
            }
        }
        return true;
    }

    private LocalDateTime parseMockTime(String value, LocalDateTime now) {
        if ("now".equals(value)) {
            return now;
        }
        Matcher matcher = Pattern.compile("now-(\\d+)([mhd])").matcher(value);
        if (matcher.matches()) {
            long amount = Long.parseLong(matcher.group(1));
            return switch (matcher.group(2)) {
                case "m" -> now.minusMinutes(amount);
                case "h" -> now.minusHours(amount);
                case "d" -> now.minusDays(amount);
                default -> throw new IllegalArgumentException("不支持的时间单位");
            };
        }
        return LocalDateTime.parse(value, LOG_TIME);
    }

    private Map<String, ArrayNode> readScenarios() {
        Map<String, ArrayNode> result = new LinkedHashMap<>();
        List<String> names = List.of("quality_auth_stream_filtered", "color_header_mismatch",
            "color_instance_unhealthy_fallback", "uat_baseline_release_regression", "entry_e2e_vip_expired",
            "entry_e2e_coupon_not_supported", "entry_e2e_strategy_timeout", "entry_e2e_bangumi_latest_episode");
        names.forEach(name -> result.put(name, (ArrayNode) read("mock/scenario-" + name + ".json")));
        result.putAll(readLinkedRpcScenarios());
        return result;
    }

    /** 加载 Python 评测使用的跨服务 Trace 场景，保证固定 TraceId 能直接命中 Java Mock。 */
    private Map<String, ArrayNode> readLinkedRpcScenarios() {
        Map<String, List<SourceLog>> playerLogs = readSourceLogs(PLAYER_SOURCE);
        Map<String, List<SourceLog>> playauthLogs = readSourceLogs(PLAYAUTH_SOURCE);
        Map<String, ArrayNode> result = new LinkedHashMap<>();
        int index = 0;
        for (Map.Entry<String, List<SourceLog>> item : playerLogs.entrySet()) {
            index++;
            List<LinkedLog> linkedLogs = linkScenario(item.getKey(), item.getValue(),
                playauthLogs.getOrDefault(item.getKey(), List.of()));
            int minuteOffset = (index - 1) % 60 + 1;
            ArrayNode rows = objectMapper.createArrayNode();
            for (int sequence = 1; sequence <= linkedLogs.size(); sequence++) {
                rows.add(toLogNode(linkedLogs.get(sequence - 1), sequence, minuteOffset));
            }
            result.put("linked_rpc_" + String.format("%03d", index) + "_" + item.getKey(), rows);
        }
        return result;
    }

    /** 按 Python 的桥接规则重排入口日志和 playauth 内部日志，去掉重复的 RPC 桥接日志。 */
    private List<LinkedLog> linkScenario(String traceId, List<SourceLog> playerLogs,
        List<SourceLog> playauthLogs) {
        List<LinkedLog> result = new ArrayList<>();
        if (playauthLogs.isEmpty()) {
            playerLogs.forEach(log -> result.add(new LinkedLog("main.bangumi.player-gateway", log)));
            return result;
        }
        SourceLog bridge = playauthLogs.get(0);
        if (!AUTH_DEPENDENCY.equals(bridge.dependency)) {
            throw new IllegalStateException("评测 Mock 的 playauth 桥接日志不合法: " + traceId);
        }
        int bridgeIndex = findBridgeIndex(traceId, playerLogs, bridge);
        playerLogs.subList(0, bridgeIndex).forEach(log -> result.add(
            new LinkedLog("main.bangumi.player-gateway", log)));
        playauthLogs.subList(1, playauthLogs.size()).forEach(log -> result.add(
            new LinkedLog("main.bangumi.playauth-service", log)));
        playerLogs.subList(bridgeIndex, playerLogs.size()).forEach(log -> result.add(
            new LinkedLog("main.bangumi.player-gateway", log)));
        return result;
    }

    private int findBridgeIndex(String traceId, List<SourceLog> playerLogs, SourceLog bridge) {
        int bridgeIndex = -1;
        for (int index = 0; index < playerLogs.size(); index++) {
            SourceLog candidate = playerLogs.get(index);
            if (bridge.message.equals(candidate.message) && AUTH_DEPENDENCY.equals(candidate.dependency)) {
                if (bridgeIndex >= 0) {
                    throw new IllegalStateException("评测 Mock 的 RPC 桥接日志不唯一: " + traceId);
                }
                bridgeIndex = index;
            }
        }
        if (bridgeIndex < 0) {
            throw new IllegalStateException("评测 Mock 缺少 RPC 桥接日志: " + traceId);
        }
        return bridgeIndex;
    }

    /** 解析原始日志源，只保留 Python EvaluationLogStore 对外暴露的字段。 */
    private Map<String, List<SourceLog>> readSourceLogs(String path) {
        Map<String, List<SourceLog>> result = new LinkedHashMap<>();
        try (InputStream input = new ClassPathResource(path).getInputStream()) {
            String content = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            for (String line : content.lines().toList()) {
                if (!line.startsWith("log.")) {
                    continue;
                }
                Matcher matcher = SOURCE_LOG.matcher(line);
                if (!matcher.matches()) {
                    throw new IllegalStateException("评测 Mock 日志格式不合法: " + path);
                }
                SourceLog log = new SourceLog(matcher.group(1).toUpperCase(), matcher.group(2),
                    matcher.group(3), matcher.group(4));
                result.computeIfAbsent(log.traceId, ignored -> new ArrayList<>()).add(log);
            }
        } catch (IOException exception) {
            throw new IllegalStateException("读取评测 Mock 日志失败: " + path, exception);
        }
        if (result.isEmpty()) {
            throw new IllegalStateException("评测 Mock 日志为空: " + path);
        }
        return result;
    }

    /** 将原始日志转换成与 Python EvaluationLogStore 完全一致的查询行。 */
    private ObjectNode toLogNode(LinkedLog linkedLog, int sequence, int minuteOffset) {
        SourceLog source = linkedLog.source;
        String appId = linkedLog.appId;
        ObjectNode log = objectMapper.createObjectNode();
        log.put("appid", appId);
        log.put("trace_id", source.traceId);
        log.put("log.level", source.level);
        log.put("log.msg", source.message);
        log.put("path", appId.equals("main.bangumi.player-gateway")
            ? "bilibili.pgc.gateway.player.v2.PlayURL/PlayView"
            : "pgc.service.playauth.PlayAuth/PlayAuthUnite");
        log.put("caller", appId.endsWith("gateway") ? "client" : "main.bangumi.player-gateway");
        log.put("zone", "sh001");
        log.put("host.deploy_env", "prod");
        int hostSuffix = sequence % 8 + 1;
        String hostName = appId.substring(appId.lastIndexOf('.') + 1) + "-" + String.format("%02d", hostSuffix);
        log.put("host.name", hostName);
        log.put("host.ip", "10.20.10." + hostSuffix);
        log.put("color", "");
        log.put("request_id", "req-" + source.traceId.substring(0, 8));
        log.put("span_id", String.format("%016x", sequence));
        log.put("cost_ms", 25 + sequence * 7);
        log.put("code", "ERROR".equals(source.level) ? "-500" : "0");
        log.put("mid", extractMid(source));
        log.put("parameters", extractParameters(source.message));
        log.put("secondsAgo", minuteOffset * 60 - sequence);
        return log;
    }

    private int extractMid(SourceLog source) {
        Matcher matcher = MID_VALUE.matcher(source.message);
        if (matcher.find()) {
            return Integer.parseInt(matcher.group(1));
        }
        Matcher traceMatcher = TRACE_MID.matcher(source.traceId);
        return traceMatcher.find() ? Integer.parseInt(traceMatcher.group(1)) : 0;
    }

    private String extractParameters(String message) {
        ObjectNode parameters = objectMapper.createObjectNode();
        for (ParameterPattern item : PARAMETER_PATTERNS) {
            Matcher matcher = item.pattern.matcher(message);
            if (!matcher.find()) {
                continue;
            }
            String value = matcher.group(1);
            if (value.chars().allMatch(Character::isDigit)) {
                // Python 整数没有固定宽度，aid/cid 可能超过 int 范围，因此按 long 保留原值。
                parameters.put(item.name, Long.parseLong(value));
            } else {
                parameters.put(item.name, value);
            }
        }
        return parameters.isEmpty() ? "" : parameters.toString();
    }

    private JsonNode read(String path) {
        try (InputStream input = new ClassPathResource(path).getInputStream()) {
            return objectMapper.readTree(input);
        } catch (IOException | JacksonException exception) {
            throw new IllegalStateException("读取 MCP Mock 数据失败: " + path, exception);
        }
    }

    private ObjectNode success(JsonNode data) {
        ObjectNode response = objectMapper.createObjectNode();
        response.put("code", 0);
        response.put("message", "success");
        response.set("data", data);
        return response;
    }

    private ObjectNode traceEnvelope() {
        ObjectNode response = objectMapper.createObjectNode();
        response.put("code", 0);
        response.put("message", "success");
        response.put("ttl", 0);
        return response;
    }

    private ObjectNode error(int code, String message) {
        ObjectNode response = objectMapper.createObjectNode();
        response.put("code", code);
        response.put("message", message);
        response.putNull("data");
        return response;
    }

    private ArrayNode slice(ArrayNode source, int page, int pageSize) {
        ArrayNode result = objectMapper.createArrayNode();
        int start = Math.min((page - 1) * pageSize, source.size());
        int end = Math.min(start + pageSize, source.size());
        for (int i = start; i < end; i++) {
            result.add(source.get(i).deepCopy());
        }
        return result;
    }

    private boolean same(JsonNode node, String field, String expected) {
        return expected == null || expected.isBlank() || expected.equals(node.path(field).asText());
    }

    /** 将正则编译集中在单独方法中，便于把用户输入的非法正则转换成工具失败结果。 */
    private boolean matchesRegex(String actual, String expected) {
        return Pattern.compile(expected, Pattern.CASE_INSENSITIVE).matcher(actual).find();
    }

    private boolean containsText(JsonNode values, String expected) {
        for (JsonNode value : values) {
            if (expected.equals(value.asText())) {
                return true;
            }
        }
        return false;
    }

    private String trimQuotes(String value) {
        if (value.length() >= 2 && ((value.startsWith("'") && value.endsWith("'"))
            || (value.startsWith("\"") && value.endsWith("\"")))) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    private JsonNode text(String value) {
        return objectMapper.getNodeFactory().textNode(value);
    }

    private String redisMget(int clusterId, String keys) {
        if (keys.isBlank()) {
            throw new IllegalArgumentException("mget 命令需要至少一个 redis key");
        }
        String[] redisKeys = keys.trim().split("\\s+");
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < redisKeys.length; i++) {
            rows.add(redisMgetRow(clusterId, redisKeys[i], i + 1));
        }
        return String.join("\n", rows);
    }

    private String redisMgetRow(int clusterId, String key, int index) {
        JsonNode entry = redisClusterContent.path(String.valueOf(clusterId)).path(key);
        if (entry.isMissingNode()) {
            return index + ") (nil)";
        }
        String value = "string".equals(entry.path("type").asText()) ? "\"" + entry.path("value").asText() + "\""
            : "(error) WRONGTYPE Operation against a key holding the wrong kind of value";
        return index + ") " + value;
    }

    private String redisMeta(String command, String key) {
        return switch (command) {
            case "ping" -> "PONG";
            case "echo" -> key;
            case "info" -> "redis_version:7.0.12\nrole:master\nconnected_clients:184\nused_memory_human:18.6G";
            case "config get" -> "1) \"maxmemory-policy\"\n2) \"volatile-lru\"";
            case "select" -> "OK";
            default -> "(nil)";
        };
    }

    private String redisSingleValue(String command, JsonNode entry) {
        if (entry.isMissingNode()) {
            return switch (command) {
                case "ttl" -> "-2";
                case "exists", "llen", "scard", "zcard" -> "0";
                case "type" -> "none";
            case "hgetall", "lrange", "zrange" -> "(empty list or set)";
            case "smembers" -> "(empty set)";
                default -> "(nil)";
            };
        }
        if ("ttl".equals(command)) {
            return entry.path("ttl").asText("-1");
        }
        if ("exists".equals(command)) {
            return "1";
        }
        if ("type".equals(command)) {
            return entry.path("type").asText();
        }
        if (Set.of("hget", "zscore").contains(command)) {
            throw new IllegalArgumentException("mock 版 " + command
                + " 需要额外参数，当前工具不支持单独参数");
        }
        return renderTyped(command, entry);
    }

    private String renderTyped(String command, JsonNode entry) {
        String type = entry.path("type").asText();
        String expected = Map.of("get", "string", "hgetall", "hash", "lrange", "list", "llen", "list",
            "smembers", "set", "scard", "set", "zrange", "zset", "zcard", "zset").get(command);
        if (!type.equals(expected)) {
            return "(error) WRONGTYPE Operation against a key holding the wrong kind of value";
        }
        if ("get".equals(command)) {
            return entry.path("value").asText();
        }
        if ("llen".equals(command) || "scard".equals(command) || "zcard".equals(command)) {
            return String.valueOf(entry.path("value").size());
        }
        if ("hgetall".equals(command)) {
            return renderHash(entry.path("value"));
        }
        if ("smembers".equals(command)) {
            List<String> values = new ArrayList<>();
            entry.path("value").forEach(item -> values.add(item.asText()));
            values.sort(String::compareTo);
            return renderIndexed(values);
        }
        List<String> values = new ArrayList<>();
        entry.path("value").forEach(item -> values.add(item.isArray()
            ? item.path(0).asText() : item.asText()));
        return renderIndexed(values);
    }

    private String renderHash(JsonNode value) {
        List<String> rows = new ArrayList<>();
        int index = 1;
        for (Map.Entry<String, JsonNode> item : value.properties()) {
            rows.add((index++) + ") \"" + item.getKey() + "\"");
            rows.add((index++) + ") \"" + item.getValue().asText() + "\"");
        }
        return String.join("\n", rows);
    }

    private String renderIndexed(List<String> values) {
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < values.size(); i++) {
            rows.add((i + 1) + ") \"" + values.get(i) + "\"");
        }
        return String.join("\n", rows);
    }

    private ObjectNode deployment(String appId, String env, String color, String version, String status,
        String health, String detail, LocalDateTime releasedAt) {
        ObjectNode result = objectMapper.createObjectNode();
        result.put("appId", appId);
        result.put("env", env);
        result.put("color", color);
        result.put("version", version);
        result.put("releasedAt", releasedAt.format(LOG_TIME));
        result.put("releaseStatus", status);
        result.put("instanceHealth", health);
        result.put("detail", detail);
        return result;
    }

    private boolean containsText(ArrayNode values, String expected) {
        return containsText((JsonNode) values, expected);
    }

    /** 原始评测日志的最小结构；依赖字段只用于 Java 侧重建跨服务顺序。 */
    private static final class SourceLog {
        private final String level;
        private final String message;
        private final String traceId;
        private final String dependency;

        private SourceLog(String level, String message, String traceId, String dependency) {
            this.level = level;
            this.message = message;
            this.traceId = traceId;
            this.dependency = dependency;
        }
    }

    private static final class LinkedLog {
        private final String appId;
        private final SourceLog source;

        private LinkedLog(String appId, SourceLog source) {
            this.appId = appId;
            this.source = source;
        }
    }

    private static final class ParameterPattern {
        private final String name;
        private final Pattern pattern;

        private ParameterPattern(String name, Pattern pattern) {
            this.name = name;
            this.pattern = pattern;
        }
    }

    private double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
