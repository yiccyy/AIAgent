package com.aiagent.mcp.mocklog;

import com.aiagent.mcp.config.properties.MockLogProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** 独立绑定测试日志基础设施配置，不改变主业务数据源。 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MockLogProperties.class)
public class MockLogConfiguration {
}
