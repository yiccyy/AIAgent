package com.aiagent.agent.config.properties;

import com.aiagent.agent.config.properties.AppProperties.McpToolRegistryProperties;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** 验证 MCP 工具注册表刷新、陈旧容忍和发现线程池配置边界。 */
class McpToolRegistryPropertiesTests {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void shouldAcceptProductionBaseline() {
        // 1、创建约定的生产基线；2、执行配置校验；3、验证刷新和陈旧窗口关系正确。
        McpToolRegistryProperties properties = new McpToolRegistryProperties();

        assertThat(validator.validate(properties)).isEmpty();
        assertThat(properties.getRefreshIntervalSeconds()).isEqualTo(60);
        assertThat(properties.getInitialLoadTimeout()).isEqualTo(Duration.ofSeconds(2));
        assertThat(properties.getMaxStaleTime()).isEqualTo(Duration.ofMinutes(10));
    }

    @Test
    void shouldRejectStaleWindowShorterThanRefreshInterval() {
        // 1、把最大陈旧时间设置得小于刷新周期；2、执行配置校验；3、验证不会允许错误的过期窗口。
        McpToolRegistryProperties properties = new McpToolRegistryProperties();
        properties.setRefreshIntervalSeconds(60);
        properties.setMaxStaleTime(Duration.ofSeconds(30));

        assertThat(validator.validate(properties)).extracting("message")
            .contains("MCP 工具列表最大陈旧时间必须不小于刷新周期");
    }
}
