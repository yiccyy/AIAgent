package com.aiagent.mcp.tool.request;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

/** 当前时间工具请求。 */
@Getter
@Setter
public class CurrentTimeToolRequest {

    @Schema(description = "IANA 时区名称，例如 Asia/Shanghai", minLength = 1, maxLength = 64,
        defaultValue = "Asia/Shanghai", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String timeZone = "Asia/Shanghai";
}
