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
}
