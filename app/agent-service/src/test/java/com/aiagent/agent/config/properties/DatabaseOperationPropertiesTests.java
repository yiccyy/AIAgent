package com.aiagent.agent.config.properties;

import com.aiagent.agent.config.properties.AppProperties.DatabaseOperationProperties;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * 验证数据库操作线程池配置的默认值和启动期约束。
 */
class DatabaseOperationPropertiesTests {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void shouldAcceptDatabaseCapacityBaseline() {
        // 1、创建默认数据库线程池配置；2、执行启动期校验；3、验证容量保护基线。
        DatabaseOperationProperties properties = new DatabaseOperationProperties();

        assertThat(validator.validate(properties)).isEmpty();
        assertThat(properties.getWorkerCount()).isEqualTo(8);
        assertThat(properties.getQueueCapacity()).isEqualTo(16);
        assertThat(properties.getMaxQueueWait()).isEqualTo(Duration.ofMillis(200));
        assertThat(properties.getShutdownTimeout()).isEqualTo(Duration.ofSeconds(30));
    }

    @Test
    void shouldRejectInvalidDatabaseQueueAndShutdownDurations() {
        // 1、设置无效的排队和停机时长；2、执行配置校验；3、验证进程启动前拒绝。
        DatabaseOperationProperties properties = new DatabaseOperationProperties();
        properties.setMaxQueueWait(Duration.ZERO);
        properties.setShutdownTimeout(Duration.ofMinutes(3));

        assertThat(validator.validate(properties)).extracting("message").contains(
            "数据库操作最大排队时间必须在一毫秒到三十秒之间",
            "数据库操作线程池停机等待时间必须在一秒到两分钟之间");
    }
}
