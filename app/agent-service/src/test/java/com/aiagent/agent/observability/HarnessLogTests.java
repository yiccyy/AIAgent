package com.aiagent.agent.observability;

import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** 验证统一日志不会因为换行或误传业务对象泄露内容、破坏采集格式。 */
class HarnessLogTests {

    @Test
    void shouldEscapeLinesAndKeepNumericFields() {
        // 1、传入含换行的编号；2、捕获日志；3、确认单行 JSON 可还原原始编号和数值类型。
        try (HarnessLogCapture capture = new HarnessLogCapture()) {
            HarnessLog.event("TOOL_RUNNING", "task\n1").field("durationMs", 12L).field("enabled", true).info();
            assertThat(capture.messages()).singleElement().asString().startsWith(HarnessLog.PREFIX)
                .doesNotContain("\n", "\r");
            assertThat(capture.events().get(0).path("taskId").asText()).isEqualTo("task\n1");
            assertThat(capture.events().get(0).path("durationMs").isNumber()).isTrue();
            assertThat(capture.events().get(0).path("enabled").asBoolean()).isTrue();
        }
    }

    @Test
    void shouldRejectBusinessObjectsAndLimitTextSize() {
        // 1、模拟误传含密钥的对象；2、传入超长标识；3、确认无正文泄漏且字段长度受限。
        try (HarnessLogCapture capture = new HarnessLogCapture()) {
            HarnessLog.event("MODEL_REQUEST", "task-1").field("payload", Map.of("key", "secret-value"))
                .field("toolName", "x".repeat(1024)).warn();
            assertThat(capture.messages().get(0)).doesNotContain("secret-value");
            assertThat(capture.events().get(0).path("payload").asText()).isEqualTo("UNSUPPORTED_VALUE");
            assertThat(capture.events().get(0).path("toolName").asText()).hasSize(256);
        }
    }
}
