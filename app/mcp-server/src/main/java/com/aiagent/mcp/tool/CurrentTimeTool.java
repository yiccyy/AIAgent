package com.aiagent.mcp.tool;

import com.aiagent.mcp.tool.constant.ToolResultConstants;
import com.aiagent.mcp.tool.request.CurrentTimeToolRequest;
import com.aiagent.mcp.tool.specification.McpToolHandler;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 当前时间 MCP 工具，为日志、指标和链路查询提供明确的服务端时间基准。
 */
@Component
public class CurrentTimeTool implements McpToolHandler<CurrentTimeToolRequest> {

    private static final String DEFAULT_TIME_ZONE = "Asia/Shanghai";
    private static final String TOOL_NAME = "getCurrentTime";
    private static final String TOOL_DESCRIPTION =
        "获取指定时区的当前服务端时间，为排障查询提供绝对时间基准";

    @Override
    public String getToolName() {
        return TOOL_NAME;
    }

    @Override
    public String getToolDescription() {
        return TOOL_DESCRIPTION;
    }

    @Override
    public Class<CurrentTimeToolRequest> getRequestType() {
        return CurrentTimeToolRequest.class;
    }

    /**
     * 执行步骤：1、校验并解析目标时区；2、读取当前时间；
     * 3、返回时间文本和时间戳。
     */
    @Override
    public Map<String, Object> execute(CurrentTimeToolRequest request) {
        ZoneId zoneId = readZoneId(request.getTimeZone());
        ZonedDateTime currentTime = ZonedDateTime.now(zoneId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("timeZone", zoneId.getId());
        result.put("currentTime", currentTime.toOffsetDateTime().toString());
        result.put("epochMillis", currentTime.toInstant().toEpochMilli());
        return Map.of("status", ToolResultConstants.SUCCESS,
            "description", ToolResultConstants.EXECUTION_SUCCEEDED, "result", result);
    }

    /** 未传时区时使用项目默认时区，无效时区必须明确拒绝，避免生成错误查询窗口。 */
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
}
