package com.aiagent.mcp.tool.request;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

/** 当前时间工具请求。 */
@Getter
@Setter
public class CurrentTimeToolRequest {

    @Schema(description = "可选的 IANA 时区名称；未传时使用服务端系统时区", minLength = 1, maxLength = 64,
        requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String timeZone;
}
