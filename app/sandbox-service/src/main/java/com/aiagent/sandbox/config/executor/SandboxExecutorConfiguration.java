package com.aiagent.sandbox.config.executor;

import com.aiagent.sandbox.config.properties.AppProperties.SandboxWorkerProperties;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 沙箱工作线程基础设施配置。 */
@Configuration(proxyBeanMethods = false)
public class SandboxExecutorConfiguration {

    @Bean(destroyMethod = "close")
    public SandboxWorkerExecutor sandboxWorkerExecutor(SandboxWorkerProperties properties,
        MeterRegistry meterRegistry) {
        return new SandboxWorkerExecutor(properties, meterRegistry);
    }
}
