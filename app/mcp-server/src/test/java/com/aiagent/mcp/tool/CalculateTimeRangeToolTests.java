package com.aiagent.mcp.tool;

import com.aiagent.mcp.tool.constant.ToolResultConstants;
import com.aiagent.mcp.tool.request.CalculateTimeRangeToolRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 验证时间范围工具能生成确定的查询边界，并拒绝非整数回溯时长。
 */
class CalculateTimeRangeToolTests {

    private final CalculateTimeRangeTool tool = new CalculateTimeRangeTool();

    @Test
    void shouldCalculateAbsoluteTimeRange() {
        // 1、传入确定的结束时间；2、向前回溯三十分钟；3、验证时间文本和时间戳一致。
        CalculateTimeRangeToolRequest request = new CalculateTimeRangeToolRequest();
        request.setLookbackMinutes(30);
        request.setEndTime("2026-08-28T12:00:00Z");
        request.setTimeZone("UTC");

        Map<String, Object> envelope = tool.execute(request);

        assertThat(envelope).containsEntry("status", ToolResultConstants.SUCCESS);
        Map<?, ?> result = (Map<?, ?>) envelope.get("result");
        OffsetDateTime startTime = OffsetDateTime.parse(String.valueOf(result.get("startTime")));
        OffsetDateTime endTime = OffsetDateTime.parse(String.valueOf(result.get("endTime")));
        assertThat(result.get("lookbackMinutes")).isEqualTo(30);
        assertThat(result.get("timeZone")).isEqualTo("UTC");
        assertThat(Duration.between(startTime, endTime)).isEqualTo(Duration.ofMinutes(30));
        assertThat((Long) result.get("endEpochMillis") - (Long) result.get("startEpochMillis"))
            .isEqualTo(Duration.ofMinutes(30).toMillis());
    }

    @Test
    void shouldUseSystemTimeZoneWhenTimeZoneIsMissing() {
        // 1、只提供回溯时长和结束时间；2、使用服务端系统时区计算；3、验证结果没有地区时区硬编码。
        CalculateTimeRangeToolRequest request = new CalculateTimeRangeToolRequest();
        request.setLookbackMinutes(30);
        request.setEndTime("2026-08-28T12:00:00Z");

        Map<String, Object> envelope = tool.execute(request);

        Map<?, ?> result = (Map<?, ?>) envelope.get("result");
        assertThat(result.get("timeZone")).isEqualTo(ZoneId.systemDefault().getId());
    }

    @Test
    void shouldRejectMissingLookbackMinutes() {
        // 缺少回溯时长必须失败，不能静默生成错误查询范围。
        CalculateTimeRangeToolRequest request = new CalculateTimeRangeToolRequest();

        assertThatThrownBy(() -> tool.execute(request))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("lookbackMinutes 必须是整数");
    }
}
