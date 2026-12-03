package com.aiagent.agent.config.properties;

import com.aiagent.agent.config.properties.AppProperties.LlmProperties;
import com.aiagent.agent.config.properties.AppProperties.TitleModelProperties;
import com.aiagent.agent.llm.Llm;
import static org.assertj.core.api.Assertions.assertThat;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

/** 验证模型提供方配置的默认值和 DeepSeek 连接参数。 */
class LlmPropertiesTests {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void shouldAcceptDefaultProviderConfiguration() {
        // 1、创建模型提供方默认配置；2、执行校验；3、验证默认提供方、地址和模型保持DeepSeek一致。
        LlmProperties properties = new LlmProperties();

        properties.setApiKey("test-key");
        assertThat(validator.validate(properties)).isEmpty();
        assertThat(properties.getProvider()).isEqualTo("deepseek");
        assertThat(properties.getBaseUrl()).isEqualTo("https://api.deepseek.com");
        assertThat(properties.getModel()).isEqualTo("deepseek-flash");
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

    @Test
    void shouldKeepTitleModelOutsideMainModelBoundary() {
        // 1、读取标题模型默认值；2、验证使用低成本模型；
        // 3、确保主模型接口没有标题方法。
        TitleModelProperties properties = new TitleModelProperties();

        assertThat(validator.validate(properties)).isEmpty();
        assertThat(properties.getModel()).isEqualTo("deepseek-flash");
        assertThat(Llm.class.getDeclaredMethods()).extracting(java.lang.reflect.Method::getName)
            .doesNotContain("generateTitleReactive");
    }
}
