package com.aiagent.mcp.tool;

import com.aiagent.mcp.tool.constant.ToolResultConstants;
import com.aiagent.mcp.tool.request.CurrentTimeToolRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 验证当前时间工具返回指定时区的结构化时间，并拒绝无效时区。
 */
class CurrentTimeToolTests {

    private final CurrentTimeTool tool = new CurrentTimeTool();

    @Test
    void shouldReturnCurrentTimeWithRequestedTimeZone() {
        // 1、指定 UTC 时区；2、读取当前时间；3、验证结构化状态和时间基准。
        long beforeExecution = System.currentTimeMillis();
        CurrentTimeToolRequest request = new CurrentTimeToolRequest();
        request.setTimeZone("UTC");

        Map<String, Object> envelope = tool.execute(request);

        long afterExecution = System.currentTimeMillis();
        assertThat(envelope).containsEntry("status", ToolResultConstants.SUCCESS);
        Map<?, ?> result = (Map<?, ?>) envelope.get("result");
        assertThat(result.get("timeZone")).isEqualTo("UTC");
        assertThat(OffsetDateTime.parse(String.valueOf(result.get("currentTime"))).getOffset().getTotalSeconds())
            .isZero();
        assertThat((Long) result.get("epochMillis")).isBetween(beforeExecution, afterExecution);
    }

    @Test
    void shouldRejectInvalidTimeZone() {
        // 无效时区必须失败，避免后续日志查询使用错误的绝对时间。
        CurrentTimeToolRequest request = new CurrentTimeToolRequest();
        request.setTimeZone("invalid-zone");

        assertThatThrownBy(() -> tool.execute(request))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("不是有效时区");
    }

    @Test
    void shouldUseSystemTimeZoneWhenTimeZoneIsMissing() {
        // 1、不传业务时区；2、读取服务端系统时间；3、验证返回的时区来自运行环境。
        CurrentTimeToolRequest request = new CurrentTimeToolRequest();

        Map<String, Object> envelope = tool.execute(request);

        Map<?, ?> result = (Map<?, ?>) envelope.get("result");
        assertThat(result.get("timeZone")).isEqualTo(ZoneId.systemDefault().getId());
    }
}
