package com.aiagent.agent.config.properties;

import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * 验证工具调用配置默认值和组合约束。
 */
class ToolCallPropertiesTests {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void shouldAcceptProductionDefaults() {
        // 1. 创建默认配置；2. 执行 Jakarta 校验；3. 验证默认值可直接用于生产启动。
        ToolCallProperties properties = new ToolCallProperties();

        assertThat(validator.validate(properties)).isEmpty();
        assertThat(properties.getRetryInterval()).isEqualTo(Duration.ofMillis(300));
        assertThat(properties.getMaxResultCharacters()).isEqualTo(4096);
        assertThat(properties.getMaxRawResultBytes()).isEqualTo(1048576);
        assertThat(properties.getMaxToolResultTokensPerRequest()).isEqualTo(8192);
        assertThat(properties.getMaxErrorMessageCharacters()).isEqualTo(2048);
    }

    @Test
    void shouldRejectInconsistentLimitsAndRetryInterval() {
        // 1、设置超过任务总次数的单次模型响应上限和负重试间隔；2、执行校验；
        // 3、验证启动前即可发现错误配置。
        ToolCallProperties properties = new ToolCallProperties();
        properties.setMaxCallsPerTask(2);
        properties.setMaxCallsPerModelResponse(3);
        properties.setRetryInterval(Duration.ofMillis(-1));

        assertThat(validator.validate(properties)).extracting("message")
            .contains(
                "单次模型响应和重复调用上限不能超过单任务工具调用上限",
                "工具重试间隔必须在零到十秒之间");
    }
}
