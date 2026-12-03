package com.aiagent.mcp.config.properties;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Set;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * MCP 服务的应用配置根对象。
 *
 * <p>执行步骤：1、统一绑定 app 前缀；2、按工具发布和 RAG 客户端划分内部配置；
 * 3、由根对象统一触发嵌套配置校验。</p>
 */
@Getter
@Setter
@Validated
@ConfigurationProperties(prefix = "app")
public class AppProperties {

    /** MCP 工具对外发布策略配置。 */
    @Valid
    private ToolPublicationProperties toolPublication = new ToolPublicationProperties();

    /** MCP 调用 RAG 服务的客户端配置。 */
    @Valid
    private RagClientProperties ragClient = new RagClientProperties();

    /** MCP 调用日志、监控和平台服务的客户端配置。 */
    @Valid
    private DevopsClientProperties devopsClient = new DevopsClientProperties();

    /** MCP 调用沙箱服务的客户端配置。 */
    @Valid
    private SandboxClientProperties sandboxClient = new SandboxClientProperties();

    /** 代码读取工具的资源、输入和输出边界。 */
    @Valid
    private CodeReadProperties codeRead = new CodeReadProperties();

    /** MCP 工具发布策略配置。 */
    @Getter
    @Setter
    public static class ToolPublicationProperties {

        /** 默认只发布稳定工具，避免新实例启动后立即改变线上工具列表。 */
        private Set<String> exposedGroups = new LinkedHashSet<>(Set.of("stable"));
    }

    /** RAG 服务 RPC 客户端的基础设施配置，修改后需要重启 MCP 服务生效。 */
    @Getter
    @Setter
    public static class RagClientProperties {

        /** rag-service 的基础地址。 */
        @NotBlank
        private String baseUrl = "http://localhost:8201";

        /** 知识答疑使用的知识库，当前与入口定位共用 service-description。 */
        @NotBlank
        private String knowledgeBaseId = "service-description";

        /** 调用 rag-service 的单请求超时时间。 */
        @NotNull
        private Duration requestTimeout = Duration.ofSeconds(5);

        /** 1、检查超时非空；2、限制合理区间，避免 RPC 调用无限等待或错误快速失败。 */
        @AssertTrue(message = "RAG 服务请求超时必须在一百毫秒到两分钟之间")
        public boolean isRequestTimeoutValid() {
            return requestTimeout != null && requestTimeout.compareTo(Duration.ofMillis(100)) >= 0
                && requestTimeout.compareTo(Duration.ofMinutes(2)) <= 0;
        }
    }

    /** 排障平台客户端配置；地址和 Cookie 均由部署环境注入，代码中不保存账号信息。 */
    @Getter
    @Setter
    public static class DevopsClientProperties {

        /** 生产日志和平台接口地址。 */
        @NotBlank
        private String cloudBaseUrl = "http://cloud.bilibili.co";

        /** UAT 日志接口地址。 */
        @NotBlank
        private String uatCloudBaseUrl = "http://uat-cloud.bilibili.co";

        /** Redis 管理平台地址。 */
        @NotBlank
        private String overlordBaseUrl = "https://overlord.bilibili.co";

        /** Moni 指标平台地址。 */
        @NotBlank
        private String moniBaseUrl = "http://moni.bilibili.co";

        /** 发布记录接口地址；未接入发布平台时保持空值，调用会明确返回未配置。 */
        private String releaseHistoryUrl = "";

        /** 默认开启 Python 同款 Mock 数据，接入真实平台时显式关闭。 */
        private boolean mockEnabled = true;

        /** 平台通用 Cookie，通过密钥或环境变量注入，禁止写入仓库。 */
        private String cloudCookie = "";

        /** Moni 平台 Cookie，通过密钥或环境变量注入，禁止写入仓库。 */
        private String moniCookie = "";

        /** 下游平台单次请求超时，修改后重启服务生效。 */
        @NotNull
        private Duration requestTimeout = Duration.ofSeconds(30);

        /** 1、检查超时非空；2、限制请求时长，避免平台故障拖垮 MCP 工具线程。 */
        @AssertTrue(message = "排障平台请求超时必须在一百毫秒到两分钟之间")
        public boolean isRequestTimeoutValid() {
            return requestTimeout != null && requestTimeout.compareTo(Duration.ofMillis(100)) >= 0
                && requestTimeout.compareTo(Duration.ofMinutes(2)) <= 0;
        }
    }

    /** 沙箱服务客户端和隔离线程池配置，修改后需要重启 MCP 服务生效。 */
    @Getter
    @Setter
    public static class SandboxClientProperties {

        @NotBlank
        private String baseUrl = "http://localhost:8300";

        @NotBlank
        private String tenantId = "aiagent";

        @NotBlank
        private String authToken;

        @NotNull
        private Duration requestTimeout = Duration.ofSeconds(40);

        @NotNull
        private Duration pollInterval = Duration.ofMillis(200);

        @jakarta.validation.constraints.Min(1)
        @jakarta.validation.constraints.Max(64)
        private int workerCount = 4;

        @jakarta.validation.constraints.Min(0)
        @jakarta.validation.constraints.Max(1000)
        private int queueCapacity = 8;

        @NotNull
        private Duration maxQueueWait = Duration.ofMillis(200);

        @NotNull
        private Duration shutdownTimeout = Duration.ofSeconds(30);

        /** 1、保证轮询间隔为正；2、保证总等待时间足以覆盖一次轮询。 */
        @AssertTrue(message = "沙箱服务轮询间隔和请求超时配置不合法")
        public boolean isTimingConfigurationValid() {
            return pollInterval != null && requestTimeout != null && !pollInterval.isZero()
                && !pollInterval.isNegative() && requestTimeout.compareTo(pollInterval) > 0
                && maxQueueWait != null && !maxQueueWait.isNegative() && !maxQueueWait.isZero()
                && shutdownTimeout != null && !shutdownTimeout.isNegative() && !shutdownTimeout.isZero();
        }
    }

    /** 代码搜索和文件读取配置；线程池等基础设施参数修改后需要重启服务。 */
    @Getter
    @Setter
    public static class CodeReadProperties {

        /** 本地和评测使用现有 MCP Mock；关闭后必须提供真实代码仓库适配器。 */
        private boolean mockEnabled = true;

        @jakarta.validation.constraints.Min(1)
        @jakarta.validation.constraints.Max(64)
        private int workerCount = 2;

        @jakarta.validation.constraints.Min(0)
        @jakarta.validation.constraints.Max(1000)
        private int queueCapacity = 8;

        @NotNull
        private Duration maxQueueWait = Duration.ofMillis(200);

        @NotNull
        private Duration operationTimeout = Duration.ofSeconds(5);

        @NotNull
        private Duration shutdownTimeout = Duration.ofSeconds(30);

        @jakarta.validation.constraints.Min(1)
        @jakarta.validation.constraints.Max(100)
        private int maximumSearchResults = 50;

        @jakarta.validation.constraints.Min(1)
        @jakarta.validation.constraints.Max(2000)
        private int maximumQueryLength = 500;

        @jakarta.validation.constraints.Min(1)
        @jakarta.validation.constraints.Max(2000)
        private int maximumPathLength = 500;

        @jakarta.validation.constraints.Min(1)
        @jakarta.validation.constraints.Max(1000)
        private int maximumReadLines = 200;

        @jakarta.validation.constraints.Min(1024)
        @jakarta.validation.constraints.Max(1024 * 1024)
        private int maximumOutputBytes = 64 * 1024;

        /** 校验线程等待和工具执行都有明确正数上限，避免代码平台故障耗尽 MCP 工作线程。 */
        @AssertTrue(message = "代码读取线程池和超时配置不合法")
        public boolean isExecutionConfigurationValid() {
            return positive(maxQueueWait) && positive(operationTimeout) && positive(shutdownTimeout)
                && operationTimeout.compareTo(maxQueueWait) > 0;
        }

        private boolean positive(Duration value) {
            return value != null && !value.isZero() && !value.isNegative();
        }
    }
}
