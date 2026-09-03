package com.aiagent.agent.config.properties;

import com.aiagent.agent.config.properties.AppProperties.ToolExecutionProperties;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * 验证工具执行线程池配置的默认值和组合约束。
 */
class ToolExecutionPropertiesTests {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void shouldAcceptEightCoreInstanceBaseline() {
        // 1、创建 8 核实例基线配置；2、执行校验；
        // 3、验证固定线程、单波队列和任务并发值。
        ToolExecutionProperties properties = new ToolExecutionProperties();

        assertThat(validator.validate(properties)).isEmpty();
        assertThat(properties.getWorkerCount()).isEqualTo(8);
        assertThat(properties.getQueueCapacity()).isEqualTo(8);
        assertThat(properties.getMaxConcurrencyPerTask()).isEqualTo(4);
        assertThat(properties.getMaxQueueWait()).isEqualTo(Duration.ofMillis(200));
        assertThat(properties.getShutdownTimeout()).isEqualTo(Duration.ofSeconds(30));
    }

    @Test
    void shouldRejectInvalidConcurrencyAndDurations() {
        // 1、设置超过工作线程的任务并发；2、设置无效排队和停机时长；
        // 3、验证启动前拒绝。
        ToolExecutionProperties properties = new ToolExecutionProperties();
        properties.setWorkerCount(2);
        properties.setMaxConcurrencyPerTask(3);
        properties.setMaxQueueWait(Duration.ZERO);
        properties.setShutdownTimeout(Duration.ofMinutes(3));

        assertThat(validator.validate(properties)).extracting("message").contains(
            "单任务工具并发数不能超过工具工作线程数",
            "工具最大排队时间必须在一毫秒到三十秒之间",
            "工具线程池停机等待时间必须在一秒到两分钟之间");
    }
}
