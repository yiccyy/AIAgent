package com.aiagent.agent.config.tool;

import com.aiagent.agent.config.properties.AppProperties.ToolExecutionProperties;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 同步工具调用基础设施配置。
 */
@Configuration
public class ToolExecutionConfiguration {

    /** 创建同步 MCP 工具的隔离执行资源，并让线程池配置在服务重启后生效。 */
    @Bean(destroyMethod = "close")
    public ToolExecutionScheduler toolExecutionScheduler(ToolExecutionProperties properties,
        MeterRegistry meterRegistry) {
        return new ToolExecutionScheduler(properties, meterRegistry);
    }
}
