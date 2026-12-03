package com.aiagent.agent.observability.management;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** 固定白名单端点的短超时健康探测，不接受浏览器传入 URL。 */
@Service
@ConditionalOnProperty(name = "app.observability.enabled", havingValue = "true")
public class ObservationHealthService {
    private final ObservationProperties properties;
    private final JdbcTemplate jdbc;
    private final String prometheusAuthorization;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(300)).build();

    /** 装配本组件需要的可信配置与数据访问依赖。 */
    public ObservationHealthService(ObservationProperties properties, JdbcTemplate jdbc) {
        this.properties = properties;
        this.jdbc = jdbc;
        this.prometheusAuthorization = authorization(properties.getPrometheusPasswordFile());
    }

    /** 组件不可用属于独立来源状态，不能使全部业务卡片变成零。 */
    public Map<String, Object> check() {
        jdbc.queryForObject("SELECT 1", Integer.class);
        java.util.ArrayList<Map<String, Object>> sources = new java.util.ArrayList<>();
        sources.add(Map.of("source", "TASK_DB", "state", "OK", "checkedAt", Instant.now().toString()));
        sources.add(probe("PROMETHEUS", properties.getPrometheusUrl(), "/-/healthy"));
        sources.add(probe("GRAFANA", properties.getGrafanaUrl(), "/api/health"));
        Map<String, Integer> services = Map.of("AGENT_SERVICE", 8000, "MCP_SERVICE", 8100,
            "RAG_SERVICE", 8201, "RAG_MANAGER", 8200, "SANDBOX_SERVICE", 8300);
        services.forEach((name, port) -> sources.add(probe(name, "http://127.0.0.1:" + port, "/actuator/health")));
        return Map.of("checkedAt", Instant.now().toString(), "sources", sources,
            "grafanaUrl", properties.getGrafanaUrl());
    }

    /** 只探测服务端固定的本地目标，严格限制等待时间。 */
    private Map<String, Object> probe(String name, String base, String path) {
        try {
            URI uri = URI.create(base + path);
            if (!List.of("127.0.0.1", "localhost").contains(uri.getHost())) {
                throw new IllegalArgumentException("探测目标必须是明确的本地组件");
            }
            // Prometheus验证慢哈希认证会消耗时间，预留认证预算，全部探测仍受三秒查询上限约束。
            long timeout = "PROMETHEUS".equals(name) ? 1000 : "GRAFANA".equals(name) ? 500 : 150;
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(Duration.ofMillis(timeout)).GET();
            if ("PROMETHEUS".equals(name) && prometheusAuthorization != null) {
                builder.header("Authorization", prometheusAuthorization);
            }
            HttpRequest request = builder.build();
            int status = client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            return Map.of("source", name, "state", status == 200 ? "OK"
                : "UNAVAILABLE", "checkedAt", Instant.now().toString());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return Map.of("source", name, "state", "UNAVAILABLE", "checkedAt", Instant.now().toString());
        } catch (Exception exception) {
            return Map.of("source", name, "state", "UNAVAILABLE", "checkedAt", Instant.now().toString());
        }
    }

    /** 凭据只保留在服务端探测器，管理响应和前端都拿不到原始采集密码。 */
    private String authorization(String file) {
        if (file == null || file.isBlank()) {
            return null;
        }
        try {
            String value = "observer:" + java.nio.file.Files.readString(java.nio.file.Path.of(file)).strip();
            return "Basic " + java.util.Base64.getEncoder().encodeToString(
                value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.io.IOException exception) {
            throw new IllegalArgumentException("无法读取监控探测凭据文件");
        }
    }
}
