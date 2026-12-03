package com.aiagent.mcp.config.tool;

import com.aiagent.mcp.config.properties.AppProperties.SandboxClientProperties;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 沙箱服务客户端执行资源配置。 */
@Configuration(proxyBeanMethods = false)
public class SandboxClientConfiguration {

    @Bean(destroyMethod = "close")
    public SandboxClientExecutor sandboxClientExecutor(SandboxClientProperties properties,
        MeterRegistry meterRegistry) {
        return new SandboxClientExecutor(properties, meterRegistry);
    }
}
