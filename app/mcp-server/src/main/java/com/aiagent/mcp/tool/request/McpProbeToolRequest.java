package com.aiagent.mcp.tool.request;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

/** MCP 探针工具请求。 */
@Getter
@Setter
public class McpProbeToolRequest {

    @Schema(description = "需要服务端回显的文本", minLength = 1, maxLength = 1000,
        requiredMode = Schema.RequiredMode.REQUIRED)
    private String message;
}
