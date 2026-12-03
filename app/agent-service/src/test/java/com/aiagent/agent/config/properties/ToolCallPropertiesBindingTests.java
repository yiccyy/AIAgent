package com.aiagent.agent.config.properties;

import com.aiagent.agent.config.properties.AppProperties.DatabaseOperationProperties;
import com.aiagent.agent.config.properties.AppProperties.ToolExecutionProperties;
import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 验证业务策略和基础设施配置能够分别覆盖默认值。
 */
@SpringBootTest(properties = {
    "app.llm.api-key=test-key",
    "app.tool-call.max-calls-per-task=20",
    "app.tool-call.max-calls-per-model-response=5",
    "app.tool-call.max-repeated-calls=3",
    "app.tool-call.max-attempts-per-call=3",
    "app.tool-call.retry-interval=500ms",
    "app.tool-call.max-raw-result-bytes=2097152",
    "app.tool-execution.worker-count=6",
    "app.tool-execution.queue-capacity=12",
    "app.tool-execution.max-concurrency-per-task=3",
    "app.tool-execution.max-queue-wait=400ms",
    "app.database-operation.worker-count=6",
    "app.database-operation.queue-capacity=10",
    "app.database-operation.max-queue-wait=300ms",
    "spring.datasource.url=jdbc:h2:mem:binding-test;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.datasource.driver-class-name=org.h2.Driver",
    "spring.datasource.username=sa",
    "spring.datasource.password=",
})
class ToolCallPropertiesBindingTests {

    @Autowired
    private ToolCallProperties properties;

    @Autowired
    private ToolExecutionProperties executionProperties;

    @Autowired
    private DatabaseOperationProperties databaseOperationProperties;

    @Test
    void shouldBindExternalToolCallProperties() {
        // 1、启动测试上下文并绑定外部参数；2、验证业务策略和基础设施配置被覆盖。
        assertThat(properties.getMaxCallsPerTask()).isEqualTo(20);
        assertThat(properties.getMaxCallsPerModelResponse()).isEqualTo(5);
        assertThat(properties.getMaxRepeatedCalls()).isEqualTo(3);
        assertThat(properties.getMaxAttemptsPerCall()).isEqualTo(3);
        assertThat(properties.getRetryInterval()).isEqualTo(Duration.ofMillis(500));
        assertThat(properties.getMaxRawResultBytes()).isEqualTo(2097152);
        assertThat(executionProperties.getWorkerCount()).isEqualTo(6);
        assertThat(executionProperties.getQueueCapacity()).isEqualTo(12);
        assertThat(executionProperties.getMaxConcurrencyPerTask()).isEqualTo(3);
        assertThat(executionProperties.getMaxQueueWait()).isEqualTo(Duration.ofMillis(400));
        assertThat(databaseOperationProperties.getWorkerCount()).isEqualTo(6);
        assertThat(databaseOperationProperties.getQueueCapacity()).isEqualTo(10);
        assertThat(databaseOperationProperties.getMaxQueueWait()).isEqualTo(Duration.ofMillis(300));
    }
}
