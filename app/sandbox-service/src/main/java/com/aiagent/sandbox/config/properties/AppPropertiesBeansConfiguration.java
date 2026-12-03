package com.aiagent.sandbox.config.properties;

import com.aiagent.sandbox.config.properties.AppProperties.DockerRuntimeProperties;
import com.aiagent.sandbox.config.properties.AppProperties.ExecutionLimitProperties;
import com.aiagent.sandbox.config.properties.AppProperties.KubernetesRuntimeProperties;
import com.aiagent.sandbox.config.properties.AppProperties.SandboxWorkerProperties;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 将根配置中的运行时配置作为明确依赖暴露给内部组件。 */
@Configuration(proxyBeanMethods = false)
public class AppPropertiesBeansConfiguration {

    @Bean
    public SandboxWorkerProperties sandboxWorkerProperties(AppProperties properties) {
        return properties.getSandboxWorker();
    }

    @Bean
    public DockerRuntimeProperties dockerRuntimeProperties(AppProperties properties) {
        return properties.getDockerRuntime();
    }

    @Bean
    public KubernetesRuntimeProperties kubernetesRuntimeProperties(AppProperties properties) {
        return properties.getKubernetesRuntime();
    }

    @Bean
    public ExecutionLimitProperties executionLimitProperties(AppProperties properties) {
        return properties.getExecutionLimit();
    }

    @Bean
    public AppProperties.ApiSecurityProperties apiSecurityProperties(AppProperties properties) {
        return properties.getApiSecurity();
    }

    /** 统一使用 UTC 时钟持久化绝对时间，不依赖部署地区时区。 */
    @Bean
    public Clock utcClock() {
        return Clock.systemUTC();
    }
}
