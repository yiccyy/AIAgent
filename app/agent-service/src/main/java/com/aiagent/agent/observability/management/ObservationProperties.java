package com.aiagent.agent.observability.management;

import java.time.Duration;
import java.util.List;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 观测基础设施配置在重启后生效，独立于业务策略热更新。 */
@Data
@org.springframework.validation.annotation.Validated
@ConfigurationProperties("app.observability")
public class ObservationProperties {
    private boolean enabled;
    private String tenantId = "local-tenant";
    private String adminUsername = "observer";
    private String adminPasswordFile = "";
    private String cursorKeyFile = "";
    private List<String> allowedOrigins = List.of("http://127.0.0.1:5173", "http://localhost:5173");
    private Duration sessionIdle = Duration.ofMinutes(30);
    private Duration sessionLifetime = Duration.ofHours(8);
    @jakarta.validation.constraints.Min(1)
    private int queryWorkers = 2;
    @jakarta.validation.constraints.Min(1)
    private int queryQueueCapacity = 2;
    private Duration queryMaxQueueWait = Duration.ofMillis(200);
    @jakarta.validation.constraints.Min(1)
    private int writeWorkers = 1;
    @jakarta.validation.constraints.Min(1)
    private int writeQueueCapacity = 16;
    private Duration writeMaxQueueWait = Duration.ofSeconds(2);
    private Duration queryTimeout = Duration.ofSeconds(3);
    @jakarta.validation.constraints.Min(1)
    private int sqlTimeoutSeconds = 2;
    private Duration readCacheTtl = Duration.ofSeconds(5);
    private long readCacheMaxSize = 200;
    private String prometheusUrl = "http://127.0.0.1:19090";
    private String prometheusPasswordFile = "";
    private String grafanaUrl = "http://127.0.0.1:13000";
}
