package com.aiagent.mcp.config.tool;

import com.aiagent.mcp.config.properties.AppProperties.CodeReadProperties;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 代码读取专用执行资源配置。 */
@Configuration(proxyBeanMethods = false)
public class CodeReadConfiguration {

    @Bean(destroyMethod = "close")
    public CodeReadExecutor codeReadExecutor(CodeReadProperties properties, MeterRegistry meterRegistry) {
        return new CodeReadExecutor(properties, meterRegistry);
    }
}
