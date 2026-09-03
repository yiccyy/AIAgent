package com.aiagent.mcp.tool;

import com.aiagent.mcp.tool.constant.ToolResultConstants;
import com.aiagent.mcp.tool.request.McpProbeToolRequest;
import com.aiagent.mcp.tool.specification.McpToolHandler;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * MCP 探针工具，用于验证 Spring AI SSE 连接、工具发现和工具调用链路。
 */
@Component
public class McpProbeTool implements McpToolHandler<McpProbeToolRequest> {

    private static final String TOOL_NAME = "mcp_service_echo";
    private static final String TOOL_DESCRIPTION = "回显输入文本，并返回 MCP 服务端当前时间";

    @Override
    public String getToolName() {
        return TOOL_NAME;
    }

    @Override
    public String getToolDescription() {
        return TOOL_DESCRIPTION;
    }

    @Override
    public Class<McpProbeToolRequest> getRequestType() {
        return McpProbeToolRequest.class;
    }

    /** 返回带服务端时间的探针结果，用于验证 MCP 发现、调用和结果回传链路。 */
    @Override
    public Map<String, Object> execute(McpProbeToolRequest request) {
        if (request.getMessage() == null || request.getMessage().isBlank()) {
            throw new IllegalArgumentException("message 不能为空");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("message", request.getMessage());
        result.put("serverTime", OffsetDateTime.now().toString());
        return Map.of("status", ToolResultConstants.SUCCESS,
            "description", ToolResultConstants.EXECUTION_SUCCEEDED, "result", result);
    }
}
