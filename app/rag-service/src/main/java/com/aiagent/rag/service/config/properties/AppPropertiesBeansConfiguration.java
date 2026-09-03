package com.aiagent.rag.service.config.properties;

import com.aiagent.rag.service.config.properties.AppProperties.ElasticsearchProperties;
import com.aiagent.rag.service.config.properties.AppProperties.RagIngestionProperties;
import com.aiagent.rag.service.config.properties.AppProperties.RagRetrievalProperties;
import com.aiagent.rag.service.config.properties.AppProperties.ServiceEntryProperties;
import com.aiagent.rag.service.config.properties.AppProperties.SiliconFlowProperties;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 暴露 RAG 应用配置的内部配置域，所有对象均来自同一个 AppProperties 根实例。 */
@Configuration(proxyBeanMethods = false)
public class AppPropertiesBeansConfiguration {

    /** 1、读取根配置；2、暴露 Elasticsearch 配置引用。 */
    @Bean
    public AppProperties.ElasticsearchProperties elasticsearchProperties(AppProperties properties) {
        return properties.getElasticsearch();
    }

    /** 1、读取根配置；2、暴露模型服务配置引用。 */
    @Bean
    public AppProperties.SiliconFlowProperties siliconFlowProperties(AppProperties properties) {
        return properties.getSiliconFlow();
    }

    /** 1、读取根配置；2、暴露检索策略配置引用。 */
    @Bean
    public AppProperties.RagRetrievalProperties ragRetrievalProperties(AppProperties properties) {
        return properties.getRagRetrieval();
    }

    /** 1、读取根配置；2、暴露文档入库容量配置引用。 */
    @Bean
    public AppProperties.RagIngestionProperties ragIngestionProperties(AppProperties properties) {
        return properties.getRagIngestion();
    }

    /** 1、读取根配置；2、暴露入口服务检索策略配置引用。 */
    @Bean
    public ServiceEntryProperties serviceEntryProperties(AppProperties properties) {
        return properties.getServiceEntry();
    }
}
