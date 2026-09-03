package com.aiagent.rag.manager.config.properties;

import jakarta.validation.Valid;
import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * RAG 管理服务的应用配置根对象。
 *
 * <p>执行步骤：1、统一绑定 app 前缀；2、将内部服务客户端配置作为嵌套对象保存；
 * 3、由根配置统一管理配置绑定生命周期。</p>
 */
@Getter
@Setter
@Validated
@ConfigurationProperties(prefix = "app")
public class AppProperties {

    /** 管理服务调用内部 RAG 服务的客户端配置。 */
    @Valid
    private RagServiceClientProperties ragService = new RagServiceClientProperties();

    /** rag-manager 调用 rag-service 的基础设施配置。 */
    @Getter
    @Setter
    public static class RagServiceClientProperties {

        /** rag-service 的基础地址。 */
        private String baseUrl = "http://localhost:8201";
        /** 调用 rag-service 的单请求超时时间。 */
        private Duration requestTimeout = Duration.ofSeconds(30);
        /** 建立 rag-service TCP 连接的最长等待时间。 */
        private Duration connectTimeout = Duration.ofSeconds(3);
    }
}
