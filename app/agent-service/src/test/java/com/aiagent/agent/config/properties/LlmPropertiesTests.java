package com.aiagent.agent.config.properties;

import com.aiagent.agent.config.properties.AppProperties.LlmProperties;
import static org.assertj.core.api.Assertions.assertThat;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

/** 验证模型提供方配置的默认值和 DeepSeek 连接参数。 */
class LlmPropertiesTests {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void shouldAcceptDefaultProviderConfiguration() {
        // 1、创建模型提供方默认配置；2、执行校验；3、验证默认仍然使用现有百炼模型。
        LlmProperties properties = new LlmProperties();

        properties.setApiKey("test-key");
        assertThat(validator.validate(properties)).isEmpty();
        assertThat(properties.getProvider()).isEqualTo("qwen");
        assertThat(properties.getBaseUrl()).isEqualTo("https://dashscope.aliyuncs.com/compatible-mode/v1");
        assertThat(properties.getModel()).isEqualTo("qwen3.7-flash");
        assertThat(properties.isThinkingEnabled()).isFalse();
    }

    @Test
    void shouldBindDeepSeekProperties() {
        // 1、设置 DeepSeek 配置；2、执行校验；3、验证提供方切换只改变适配器装配。
        LlmProperties properties = new LlmProperties();
        properties.setProvider("deepseek");
        properties.setApiKey("test-key");
        properties.setBaseUrl("https://example.com");
        properties.setModel("deepseek-reasoner");

        assertThat(validator.validate(properties)).isEmpty();
        assertThat(properties.getApiKey()).isEqualTo("test-key");
        assertThat(properties.getBaseUrl()).isEqualTo("https://example.com");
        assertThat(properties.getModel()).isEqualTo("deepseek-reasoner");
    }
}
