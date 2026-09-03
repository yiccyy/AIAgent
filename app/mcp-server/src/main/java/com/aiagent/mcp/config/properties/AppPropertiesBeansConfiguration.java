package com.aiagent.mcp.config.properties;

import com.aiagent.mcp.config.properties.AppProperties.RagClientProperties;
import com.aiagent.mcp.config.properties.AppProperties.ToolPublicationProperties;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 暴露 MCP 应用配置的内部配置域，所有对象均来自同一个 AppProperties 根实例。 */
@Configuration(proxyBeanMethods = false)
public class AppPropertiesBeansConfiguration {

    /** 1、读取根配置；2、暴露工具发布配置引用。 */
    @Bean
    public AppProperties.ToolPublicationProperties toolPublicationProperties(AppProperties properties) {
        return properties.getToolPublication();
    }

    /** 1、读取根配置；2、暴露 RAG 客户端配置引用。 */
    @Bean
    public AppProperties.RagClientProperties ragClientProperties(AppProperties properties) {
        return properties.getRagClient();
    }
}
