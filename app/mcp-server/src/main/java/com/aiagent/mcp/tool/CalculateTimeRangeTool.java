package com.aiagent.mcp.tool;

import com.aiagent.mcp.tool.constant.ToolResultConstants;
import com.aiagent.mcp.tool.request.CalculateTimeRangeToolRequest;
import com.aiagent.mcp.tool.specification.McpToolHandler;

import java.time.DateTimeException;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 时间范围计算 MCP 工具，把排障回溯时长转换为日志和指标查询使用的绝对时间范围。
 */
@Component
public class CalculateTimeRangeTool implements McpToolHandler<CalculateTimeRangeToolRequest> {

    private static final String DEFAULT_TIME_ZONE = "Asia/Shanghai";
    private static final int MAX_LOOKBACK_MINUTES = 10_080;
    private static final String TOOL_NAME = "calculateTimeRange";
    private static final String TOOL_DESCRIPTION =
        "根据结束时间和回溯分钟数计算日志、指标查询使用的绝对时间范围";

    @Override
    public String getToolName() {
        return TOOL_NAME;
    }

    @Override
    public String getToolDescription() {
        return TOOL_DESCRIPTION;
    }

    @Override
    public Class<CalculateTimeRangeToolRequest> getRequestType() {
        return CalculateTimeRangeToolRequest.class;
    }

    /**
     * 执行步骤：1、校验时区和回溯时长；2、解析结束时间或读取当前时间；
     * 3、计算开始时间；4、返回带时间戳的查询范围。
     */
    @Override
    public Map<String, Object> execute(CalculateTimeRangeToolRequest request) {
        ZoneId zoneId = readZoneId(request.getTimeZone());
        int lookbackMinutes = readLookbackMinutes(request.getLookbackMinutes());
        ZonedDateTime endTime = readEndTime(request.getEndTime(), zoneId);
        ZonedDateTime startTime = endTime.minusMinutes(lookbackMinutes);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("timeZone", zoneId.getId());
        result.put("lookbackMinutes", lookbackMinutes);
        result.put("startTime", startTime.toOffsetDateTime().toString());
        result.put("endTime", endTime.toOffsetDateTime().toString());
        result.put("startEpochMillis", startTime.toInstant().toEpochMilli());
        result.put("endEpochMillis", endTime.toInstant().toEpochMilli());
        return Map.of("status", ToolResultConstants.SUCCESS,
            "description", ToolResultConstants.EXECUTION_SUCCEEDED, "result", result);
    }

    private ZoneId readZoneId(Object value) {
        String timeZone = value == null ? DEFAULT_TIME_ZONE : String.valueOf(value).trim();
        if (timeZone.isEmpty()) {
            throw new IllegalArgumentException("timeZone 不能为空");
        }
        try {
            return ZoneId.of(timeZone);
        } catch (DateTimeException exception) {
            throw new IllegalArgumentException("timeZone 不是有效时区: " + timeZone, exception);
        }
    }

    /** 同时校验数值类型、整数精度和范围，避免绕过 JSON Schema 的调用产生截断。 */
    private int readLookbackMinutes(Object value) {
        if (!(value instanceof Number number)) {
            throw new IllegalArgumentException("lookbackMinutes 必须是整数");
        }
        double decimalValue = number.doubleValue();
        if (!Double.isFinite(decimalValue) || decimalValue != Math.rint(decimalValue)) {
            throw new IllegalArgumentException("lookbackMinutes 必须是整数");
        }
        long longValue = number.longValue();
        if (longValue < 1 || longValue > MAX_LOOKBACK_MINUTES) {
            throw new IllegalArgumentException("lookbackMinutes 必须在 1 到 10080 之间");
        }
        return (int) longValue;
    }

    /** 未传结束时间时以服务端当前时间为准，传入时必须包含明确的 UTC 偏移量。 */
    private ZonedDateTime readEndTime(Object value, ZoneId zoneId) {
        if (value == null) {
            return ZonedDateTime.now(zoneId);
        }
        String endTime = String.valueOf(value).trim();
        try {
            return OffsetDateTime.parse(endTime).atZoneSameInstant(zoneId);
        } catch (DateTimeException exception) {
            throw new IllegalArgumentException("endTime 必须是包含 UTC 偏移量的 ISO-8601 时间", exception);
        }
    }
}
