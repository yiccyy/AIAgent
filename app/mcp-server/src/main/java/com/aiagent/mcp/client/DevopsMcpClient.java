package com.aiagent.mcp.client;

import com.aiagent.mcp.code.CodeReadService;
import com.aiagent.mcp.code.model.CodeVersionInfo;
import com.aiagent.mcp.config.properties.AppProperties.DevopsClientProperties;
import com.aiagent.mcp.tool.request.QueryLogToolRequest;
import com.aiagent.mcp.tool.request.QueryMoniHttpToolRequest;
import com.aiagent.mcp.tool.request.QueryMoniToolRequest;
import com.aiagent.mcp.tool.request.QueryServiceReleaseHistoryToolRequest;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 排障平台 HTTP 客户端，负责把 MCP 参数转换成各平台的原生请求。 */
@Component
public class DevopsMcpClient {

    private static final String LOG_QUERY_PATH = "/api/v1/billions/log-query/search";
    private static final String TRACE_LOG_APPS_PATH = "/api/v1/billions/log-query/trace-logapps";
    private static final String TRACE_LOG_SEARCH_PATH = "/api/v1/billions/log-query/trace-log-search";
    private static final String NAVIGATOR_INTERFACE_PATH = "/navigator/console/api/v1/rate/limiter/query/list";
    private static final String NAVIGATOR_RULE_PATH = "/navigator/console/api/v1/rate/limiter/query/sub/list";
    private static final String NAVIGATOR_DETAIL_PATH = "/navigator/console/api/v1/rate/limiter/query/detail";
    private static final String MONI_QUERY_PATH = "/api/ds/query";
    private static final String REDIS_CLUSTER_PATH = "/overlord/api/v2/app/cluster/list";
    private static final String REDIS_COMMAND_PATH = "/overlord/api/v2/command";
    private static final String PALADIN_PATH = "/api/v1/paladin/config/itemAll";
    private static final DateTimeFormatter MONI_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final String MONI_DATASOURCE_UID = "hdHKdImNz";

    private final RestClient cloudClient;
    private final RestClient uatCloudClient;
    private final RestClient overlordClient;
    private final RestClient moniClient;
    private final RestClient releaseHistoryClient;
    private final DevopsClientProperties properties;
    private final ObjectMapper objectMapper;
    private final DevopsMockDataService mockDataService;
    private final CodeReadService codeReadService;

    public DevopsMcpClient(DevopsClientProperties properties, ObjectMapper objectMapper,
        DevopsMockDataService mockDataService, CodeReadService codeReadService) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.mockDataService = mockDataService;
        this.codeReadService = codeReadService;
        this.cloudClient = buildClient(properties.getCloudBaseUrl(), properties.getRequestTimeout());
        this.uatCloudClient = buildClient(properties.getUatCloudBaseUrl(), properties.getRequestTimeout());
        this.overlordClient = buildClient(properties.getOverlordBaseUrl(), properties.getRequestTimeout());
        this.moniClient = buildClient(properties.getMoniBaseUrl(), properties.getRequestTimeout());
        this.releaseHistoryClient = properties.getReleaseHistoryUrl().isBlank()
            ? null : buildClient(properties.getReleaseHistoryUrl(), properties.getRequestTimeout());
    }

    /** 查询日志平台中的单个应用日志。 */
    public JsonNode queryLog(QueryLogToolRequest request, String env) {
        if (properties.isMockEnabled()) {
            return mockDataService.queryLogs(request.getQuery(), request.getAppId(), request.getFromTime(),
                request.getToTime(), env, request.getPage(), request.getPageSize());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("from", request.getFromTime());
        body.put("to", request.getToTime());
        body.put("appId", request.getAppId());
        body.put("query", request.getQuery());
        body.put("page", request.getPage());
        body.put("pageSize", request.getPageSize());
        body.put("orderDesc", true);
        body.put("caseInsensitive", false);
        body.put("querySourceMode", "AUTO");
        body.put("orderField", "");
        return postJson(cloudClient(env), LOG_QUERY_PATH, body, properties.getCloudCookie());
    }

    /** 根据日志条件查询唯一 traceId 列表。 */
    public JsonNode queryTraceIds(QueryLogToolRequest request, String env) {
        if (properties.isMockEnabled()) {
            return mockDataService.queryTraceIds(request.getQuery(), request.getAppId(), request.getFromTime(),
                request.getToTime(), env, request.getPage(), request.getPageSize());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("from", request.getFromTime());
        body.put("to", request.getToTime());
        body.put("appId", request.getAppId());
        body.put("query", request.getQuery());
        body.put("page", request.getPage());
        body.put("pageSize", request.getPageSize());
        body.put("orderDesc", true);
        body.put("caseInsensitive", false);
        body.put("querySourceMode", "AUTO");
        body.put("orderField", "");
        body.put("select", List.of("traceId"));
        return postJson(cloudClient(env), LOG_QUERY_PATH, body, properties.getCloudCookie());
    }

    /** 查询 trace 关联的应用列表。 */
    public JsonNode queryTraceApps(String traceId) {
        if (properties.isMockEnabled()) {
            return mockDataService.queryTraceApps(traceId);
        }
        return postJson(cloudClient, TRACE_LOG_APPS_PATH, Map.of("traceId", traceId), properties.getCloudCookie());
    }

    /** 查询 trace 完整日志；未指定应用时先查询关联应用，保证下游请求参数完整。 */
    public JsonNode queryTraceLogs(String traceId, List<String> appIds, String query) {
        if (properties.isMockEnabled()) {
            return mockDataService.queryTraceLogs(traceId, appIds, query);
        }
        List<String> normalizedAppIds = appIds;
        if (normalizedAppIds == null || normalizedAppIds.isEmpty()) {
            normalizedAppIds = traceAppIds(traceId);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("reqType", 1);
        body.put("traceId", traceId);
        body.put("appIds", normalizedAppIds);
        body.put("query", query == null ? "" : query);
        body.put("orderDesc", true);
        body.put("caseInsensitive", false);
        body.put("orderField", "");
        return postJson(cloudClient, TRACE_LOG_SEARCH_PATH, body, properties.getCloudCookie());
    }

    /** 按应用和机房串行查询限流规则，再补齐每条规则的详细配置。 */
    public JsonNode queryRateLimitRules(String appId, String zone) {
        if (properties.isMockEnabled()) {
            return mockDataService.queryRateLimitRules(appId, zone);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("appId", appId);
        body.put("pageNum", 1);
        body.put("pageSize", 1000);
        body.put("type", 0);
        body.put("subType", 1);
        body.put("apiList", List.of());
        body.put("deployEnv", "prod");
        JsonNode interfaces = postJson(cloudClient, NAVIGATOR_INTERFACE_PATH, body, properties.getCloudCookie());
        ArrayNode result = objectMapper.createArrayNode();
        for (JsonNode interfaceNode : dataArray(interfaces)) {
            appendRateLimitRules(result, appId, zone, interfaceNode);
        }
        return result;
    }

    /** 查询应用关联的 Redis 集群，并只返回工具需要的稳定字段。 */
    public JsonNode queryRedisClusters(String appId, String authorizationToken) {
        if (properties.isMockEnabled()) {
            return mockDataService.queryRedisClusters(appId);
        }
        JsonNode response = getJsonWithAuthorization(overlordClient, REDIS_CLUSTER_PATH, Map.of(
            "page_size", "20", "page_num", "1", "sort_by", "", "is_fuzzy", "true", "query_string", appId),
            authorizationToken);
        ArrayNode result = objectMapper.createArrayNode();
        for (JsonNode item : response.path("data").path("records")) {
            ObjectNode cluster = result.addObject();
            cluster.put("id", item.path("id").asInt());
            cluster.put("name", item.path("name").asText(""));
            cluster.put("alias", item.path("alias").asText(""));
        }
        if (!response.path("success").asBoolean(false)) {
            throw new IllegalStateException("Redis 集群查询失败: "
                + response.path("message").asText("未知错误"));
        }
        return result;
    }

    /** 通过 Redis 平台执行只读命令，并返回平台原始输出内容。 */
    public JsonNode queryRedisValue(int clusterId, String command, String redisKey, String authorizationToken) {
        if (properties.isMockEnabled()) {
            return mockDataService.queryRedisValue(clusterId, command, redisKey);
        }
        Map<String, Object> body = Map.of("cluster_id", clusterId, "command", command + " " + redisKey);
        JsonNode response = postJsonWithAuthorization(overlordClient, REDIS_COMMAND_PATH, body, authorizationToken);
        if (!response.path("success").asBoolean(false)) {
            throw new IllegalStateException("Redis 值查询失败: "
                + response.path("message").asText("未知错误"));
        }
        return response.path("data").path("output").path("content");
    }

    /** 查询 Moni 的 gRPC 指标。 */
    public JsonNode queryMoni(QueryMoniToolRequest request) {
        if (properties.isMockEnabled()) {
            return mockDataService.queryMoni(request.getStartTime(), request.getEndTime(), request.getAppId(),
                request.getEnv(), request.getZone(), request.getCallerAppId(), request.getCluster(),
                request.getMethodInclude(), request.getCode(), request.getGroupBy(), request.getInstanceName(),
                request.getMaxDataPoints());
        }
        String expression = buildMetricExpression("grpc_server_requests_code_total", request.getAppId(),
            request.getEnv(), request.getZone(), request.getCallerAppId(), request.getCluster(),
            request.getMethodInclude(), request.getCode(), null, request.getInstanceName(), request.getGroupBy());
        return queryMoni(request.getStartTime(), request.getEndTime(), expression, "grpc", request.getGroupBy(),
            request.getMaxDataPoints());
    }

    /** 查询 Moni 的 HTTP 指标。 */
    public JsonNode queryMoniHttp(QueryMoniHttpToolRequest request) {
        if (properties.isMockEnabled()) {
            return mockDataService.queryMoniHttp(request.getStartTime(), request.getEndTime(), request.getAppId(),
                request.getEnv(), request.getZone(), request.getCallerAppId(), request.getCluster(),
                request.getPathInclude(), request.getCode(), request.getGroupBy(), request.getInstanceName(),
                request.getMaxDataPoints());
        }
        String expression = buildMetricExpression("http_server_requests_code_total", request.getAppId(),
            request.getEnv(), request.getZone(), request.getCallerAppId(), request.getCluster(), null,
            request.getCode(), request.getPathInclude(), request.getInstanceName(), request.getGroupBy());
        return queryMoni(request.getStartTime(), request.getEndTime(), expression, "http", request.getGroupBy(),
            request.getMaxDataPoints());
    }

    /** 查询发布记录；发布平台地址未配置时明确失败，避免用伪造数据掩盖缺少依赖。 */
    public JsonNode queryReleaseHistory(QueryServiceReleaseHistoryToolRequest request) {
        JsonNode response;
        if (properties.isMockEnabled()) {
            response = mockDataService.queryReleaseHistory(request.getAppId(), request.getEnv(), request.getColor(),
                request.getFromTime(), request.getToTime());
        } else if (releaseHistoryClient == null) {
            throw new IllegalStateException(
                "发布记录查询接口未配置，请设置 app.devops-client.release-history-url");
        } else {
            Map<String, String> query = new LinkedHashMap<>();
            query.put("app_id", request.getAppId());
            query.put("env", request.getEnv());
            query.put("color", request.getColor());
            query.put("from_time", request.getFromTime());
            query.put("to_time", request.getToTime());
            response = getJson(releaseHistoryClient, "", query, properties.getCloudCookie());
        }
        return enrichCodeVersions(response, request.getAppId());
    }

    /** 为发布记录补齐镜像构建对应的仓库、分支和 commitId，模型无需自行拼接平台信息。 */
    private JsonNode enrichCodeVersions(JsonNode response, String appId) {
        if (!(response instanceof ObjectNode responseObject)
            || !response.at("/data/deployments").isArray()) {
            return response;
        }
        ObjectNode enriched = responseObject.deepCopy();
        for (JsonNode deployment : enriched.at("/data/deployments")) {
            if (!(deployment instanceof ObjectNode deploymentObject)) {
                continue;
            }
            String imageVersion = deployment.path("version").asText("");
            codeReadService.findVersion(appId, imageVersion)
                .ifPresent(version -> appendCodeVersion(deploymentObject, version));
        }
        return enriched;
    }

    private void appendCodeVersion(ObjectNode deployment, CodeVersionInfo version) {
        deployment.put("imageVersion", version.getImageVersion());
        deployment.put("repositoryId", version.getRepositoryId());
        deployment.put("branch", version.getBranch());
        deployment.put("commitId", version.getCommitId());
    }

    /** 查询 Paladin 配置发布信息，Cookie 由调用方按需提供，不在服务端硬编码账号。 */
    public JsonNode queryPaladinConfig(String appId, String env, String zone, String cookie) {
        if (properties.isMockEnabled()) {
            return mockDataService.queryPaladinConfig(appId, env, zone);
        }
        RestClient client = "uat".equals(env) ? uatCloudClient : cloudClient;
        String requestCookie = cookie == null || cookie.isBlank() ? properties.getCloudCookie() : cookie;
        return client.get().uri(builder -> builder.path(PALADIN_PATH).queryParam("app_uid", appId).build())
            .headers(headers -> {
                addHeaders(headers, requestCookie);
                headers.set("Location", "sh;" + zone + ";" + env);
                headers.set("Referer", client == uatCloudClient
                    ? properties.getUatCloudBaseUrl() + "/paladin/appdetail?id=" + appId
                    : properties.getCloudBaseUrl() + "/paladin/appdetail?id=" + appId);
            }).retrieve().onStatus(status -> status.isError(), (request, response) -> throwRemoteError(response))
            .body(JsonNode.class);
    }

    private void appendRateLimitRules(ArrayNode result, String appId, String zone, JsonNode interfaceNode) {
        String resourceId = interfaceNode.path("resourceId").asText("");
        int scheme = interfaceNode.path("scheme").asInt(0);
        JsonNode rules = getJson(cloudClient, NAVIGATOR_RULE_PATH, Map.of(
            "appId", appId, "resourceType", "0", "resourceId", resourceId,
            "scheme", String.valueOf(scheme), "deployEnv", "prod"), properties.getCloudCookie());
        for (JsonNode rule : dataArray(rules)) {
            if (!zone.equals(rule.path("zone").asText())) {
                continue;
            }
            JsonNode detail = getJson(cloudClient, NAVIGATOR_DETAIL_PATH,
                Map.of("ruleId", String.valueOf(rule.path("ruleId").asInt()), "deployEnv", "prod"),
                properties.getCloudCookie());
            JsonNode quota = detail.path("data").path("quota");
            ObjectNode item = objectMapper.createObjectNode();
            item.put("mode", quota.path("mode").asInt(0));
            item.put("threshold", quota.path("threshold").asInt(0));
            item.put("strangerShare", quota.path("strangerShare").asBoolean(false));
            item.set("callerConfigs", quota.path("items").isArray()
                ? quota.path("items").deepCopy() : objectMapper.createArrayNode());
            item.put("ruleId", rule.path("ruleId").asInt());
            item.put("interfaceName", resourceId);
            item.put("zone", zone);
            result.add(item);
        }
    }

    private List<String> traceAppIds(String traceId) {
        List<String> appIds = new ArrayList<>();
        JsonNode appData = queryTraceApps(traceId).path("data").path("appData");
        appIds.addAll(appData.propertyNames());
        return List.copyOf(appIds);
    }

    private JsonNode queryMoni(String startTime, String endTime, String expression, String legend,
        List<String> groupBy, Integer maxDataPoints) {
        LocalDateTime start = parseMoniTime(startTime);
        LocalDateTime end = parseMoniTime(endTime);
        if (!end.isAfter(start)) {
            throw new IllegalArgumentException("end_time 必须晚于 start_time");
        }
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("datasource", Map.of("type", "prometheus", "uid", MONI_DATASOURCE_UID));
        query.put("dsType", "influxdb");
        query.put("expr", expression);
        query.put("format", "time_series");
        query.put("hide", false);
        query.put("interval", "");
        query.put("intervalFactor", 2);
        query.put("legendFormat", metricLegend(legend, groupBy));
        query.put("policy", "default");
        query.put("refId", "B");
        query.put("resultFormat", "time_series");
        query.put("step", 2);
        query.put("tags", List.of());
        query.put("exemplar", false);
        query.put("requestId", "187B");
        query.put("utcOffsetSec", 28800);
        query.put("scopes", List.of());
        query.put("adhocFilters", List.of());
        query.put("datasourceId", 1316);
        query.put("intervalMs", 15000);
        query.put("maxDataPoints", maxDataPoints == null ? 20 : maxDataPoints);
        query.put("groupBy", defaultGroupBy());
        query.put("select", defaultSelect());
        Map<String, Object> body = Map.of("queries", List.of(query), "from", epochMillis(start),
            "to", epochMillis(end));
        return postJson(moniClient, MONI_QUERY_PATH + "?ds_type=prometheus&requestId=SQR105", body,
            properties.getMoniCookie());
    }

    private String buildMetricExpression(String metric, String appId, String env, String zone, String caller,
        String cluster, String methodInclude, String code, String pathInclude, String instanceName,
        List<String> groupBy) {
        List<String> labels = new ArrayList<>();
        labels.add(label("app", appId, "="));
        addLabel(labels, "env", env, "=");
        addLabel(labels, "zone", zone, "=");
        addLabel(labels, "caller", caller, "=");
        addLabel(labels, "cluster", cluster, "=");
        addLabel(labels, "instance_name", instanceName, "=");
        addLabel(labels, "code", code, "=");
        addLabel(labels, "method", methodInclude, "=~");
        addLabel(labels, "path", pathInclude, "=~");
        if (methodInclude == null && metric.startsWith("grpc")) {
            labels.add(label("method", ".*Ping", "!~"));
        }
        String selector = labels.isEmpty() ? "" : "{" + String.join(",", labels) + "}";
        String expression = "sum(rate(" + metric + selector + "[2m]))";
        return groupBy == null || groupBy.isEmpty()
            ? expression : expression + " by (" + String.join(",", groupBy) + ")";
    }

    private String label(String name, String value, String operator) {
        return name + operator + "\"" + escapePrometheusValue(value) + "\"";
    }

    private void addLabel(List<String> labels, String name, String value, String operator) {
        if (value != null && !value.isBlank()) {
            labels.add(label(name, value, operator));
        }
    }

    private String escapePrometheusValue(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private List<Map<String, Object>> defaultGroupBy() {
        return List.of(Map.of("params", List.of("$__interval"), "type", "time"),
            Map.of("params", List.of("null"), "type", "fill"));
    }

    private List<List<Map<String, Object>>> defaultSelect() {
        return List.of(List.of(Map.of("params", List.of("value"), "type", "field"),
            Map.of("params", List.of(), "type", "mean")));
    }

    private String metricLegend(String prefix, List<String> groupBy) {
        if (groupBy == null || groupBy.isEmpty()) {
            return prefix;
        }
        return prefix + " " + groupBy.stream().map(field -> "{" + field + "}")
            .reduce((left, right) -> left + " " + right).orElse("");
    }

    private long epochMillis(LocalDateTime time) {
        return time.toInstant(ZoneOffset.ofHours(8)).toEpochMilli();
    }

    private LocalDateTime parseMoniTime(String value) {
        return LocalDateTime.parse(value, MONI_TIME_FORMAT);
    }

    private RestClient cloudClient(String env) {
        return "uat".equals(env) ? uatCloudClient : cloudClient;
    }

    private ArrayNode dataArray(JsonNode response) {
        JsonNode data = response.path("data");
        return data.isArray() ? (ArrayNode) data : objectMapper.createArrayNode();
    }

    /** 创建平台客户端，在发送前统一绑定当前 MCP 用户，避免共享客户端保存请求级身份。 */
    private RestClient buildClient(String baseUrl, Duration timeout) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(timeout);
        requestFactory.setReadTimeout(timeout);
        return RestClient.builder().baseUrl(baseUrl).requestFactory(requestFactory)
            .requestInterceptor((request, body, execution) -> {
                McpUserContext.applyHeaders(request.getHeaders());
                return execution.execute(request, body);
            }).build();
    }

    private JsonNode postJson(RestClient client, String path, Object body, String cookie) {
        return client.post().uri(path).contentType(MediaType.APPLICATION_JSON)
            .headers(headers -> addHeaders(headers, cookie)).body(body).retrieve()
            .onStatus(status -> status.isError(), (request, response) -> throwRemoteError(response))
            .body(JsonNode.class);
    }

    private JsonNode getJson(RestClient client, String path, Map<String, ?> query, String cookie) {
        return client.get().uri(builder -> {
            builder.path(path);
            query.forEach((name, value) -> builder.queryParam(name, value));
            return builder.build();
        }).headers(headers -> addHeaders(headers, cookie)).retrieve()
            .onStatus(status -> status.isError(), (request, response) -> throwRemoteError(response))
            .body(JsonNode.class);
    }

    /** 使用 Redis 平台约定的鉴权头发送请求，避免把 token 错误当作 Cookie。 */
    private JsonNode getJsonWithAuthorization(RestClient client, String path, Map<String, ?> query, String token) {
        return client.get().uri(builder -> {
            builder.path(path);
            query.forEach((name, value) -> builder.queryParam(name, value));
            return builder.build();
        }).headers(headers -> addAuthorizationHeader(headers, token)).retrieve()
            .onStatus(status -> status.isError(), (request, response) -> throwRemoteError(response))
            .body(JsonNode.class);
    }

    /** 使用 Redis 平台约定的鉴权头发送 POST 请求。 */
    private JsonNode postJsonWithAuthorization(RestClient client, String path, Object body, String token) {
        return client.post().uri(path).contentType(MediaType.APPLICATION_JSON)
            .headers(headers -> addAuthorizationHeader(headers, token)).body(body).retrieve()
            .onStatus(status -> status.isError(), (request, response) -> throwRemoteError(response))
            .body(JsonNode.class);
    }

    private void addHeaders(org.springframework.http.HttpHeaders headers, String cookie) {
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        if (cookie != null && !cookie.isBlank()) {
            headers.set("Cookie", cookie);
        }
    }

    private void addAuthorizationHeader(org.springframework.http.HttpHeaders headers, String token) {
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        if (token != null && !token.isBlank()) {
            headers.set("x-authorization-token", token);
        }
    }

    private void throwRemoteError(ClientHttpResponse response) {
        try {
            String body = new String(response.getBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            throw new IllegalStateException("排障平台请求失败，状态码=" + response.getStatusCode().value()
                + (body.isBlank() ? "" : ": " + body));
        } catch (java.io.IOException exception) {
            throw new IllegalStateException("排障平台请求失败，且无法读取错误响应", exception);
        }
    }
}
