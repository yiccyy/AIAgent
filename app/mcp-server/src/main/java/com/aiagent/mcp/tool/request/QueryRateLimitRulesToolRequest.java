package com.aiagent.mcp.tool.request;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

/** Navigator 限流规则查询请求。 */
@Getter
@Setter
public class QueryRateLimitRulesToolRequest {

    @Schema(description = "机房 / 可用区", allowableValues = {"sh001", "sh004"},
        requiredMode = Schema.RequiredMode.REQUIRED)
    private String zone;

    @JsonProperty("app_id")
    @Schema(description = "应用 appid", requiredMode = Schema.RequiredMode.REQUIRED)
    private String appId;
}
