package com.aiagent.agent.config.properties;

import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/** 验证容量配置可以正常绑定，错误组合必须在启动时失败。 */
class ConversationCachePropertiesTests {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(TestConfiguration.class);

    @Test
    void shouldValidateDefaultsAndBindCustomLimits() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            assertThat(factory.getValidator().validate(new ConversationCacheProperties())).isEmpty();
        }
        runner.withPropertyValues("app.conversation-cache.max-bytes=262144",
            "app.conversation-cache.max-entry-bytes=16384", "app.conversation-cache.batch-bytes=32768",
            "app.conversation-cache.batch-size=20").run(context -> {
                assertThat(context).hasNotFailed();
                ConversationCacheProperties properties = context.getBean(ConversationCacheProperties.class);
                assertThat(properties.getMaxBytes()).isEqualTo(262144);
                assertThat(properties.getMaxEntryBytes()).isEqualTo(16384);
                assertThat(properties.getBatchBytes()).isEqualTo(32768);
                assertThat(properties.getBatchSize()).isEqualTo(20);
            });
    }

    @Test
    void shouldRejectInconsistentLimitsAndUnboundedValues() {
        runner.withPropertyValues("app.conversation-cache.max-entry-bytes=65536",
            "app.conversation-cache.batch-bytes=32768").run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("app.conversation-cache.max-bytes=99999999")
            .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("app.conversation-cache.batch-size=0")
            .run(context -> assertThat(context).hasFailed());
    }

    /** 只加载容量配置，不连接真实业务基础设施。 */
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ConversationCacheProperties.class)
    static class TestConfiguration {
    }
}
