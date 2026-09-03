package com.aiagent.rag.manager.config.properties;

import com.aiagent.rag.manager.config.properties.AppProperties.RagServiceClientProperties;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 暴露 RAG 管理服务配置的内部配置域，配置对象统一来自 AppProperties 根实例。 */
@Configuration(proxyBeanMethods = false)
public class AppPropertiesBeansConfiguration {

    /** 1、读取根配置；2、暴露 rag-service 客户端配置引用。 */
    @Bean
    public AppProperties.RagServiceClientProperties ragServiceClientProperties(AppProperties properties) {
        return properties.getRagService();
    }
}
