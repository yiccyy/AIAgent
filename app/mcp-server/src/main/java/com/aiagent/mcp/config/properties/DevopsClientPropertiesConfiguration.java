package com.aiagent.mcp.config.properties;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 暴露排障平台客户端配置引用，避免工具直接依赖配置根对象。 */
@Configuration(proxyBeanMethods = false)
public class DevopsClientPropertiesConfiguration {

    /** 读取 app.devops-client 配置并提供给排障平台客户端。 */
    @Bean
    public AppProperties.DevopsClientProperties devopsClientProperties(AppProperties properties) {
        return properties.getDevopsClient();
    }
}
