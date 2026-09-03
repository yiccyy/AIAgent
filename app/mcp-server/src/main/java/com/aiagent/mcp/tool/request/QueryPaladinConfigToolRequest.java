package com.aiagent.mcp.tool.request;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

/** Paladin 配置查询请求。 */
@Getter
@Setter
public class QueryPaladinConfigToolRequest {

    @JsonProperty("app_id")
    @Schema(description = "应用 appid", requiredMode = Schema.RequiredMode.REQUIRED)
    private String appId;

    @Schema(description = "环境", allowableValues = {"uat", "pre", "prod"},
        requiredMode = Schema.RequiredMode.REQUIRED)
    private String env;

    @Schema(description = "机房，默认 sh001", allowableValues = {"sh001", "sh004"}, defaultValue = "sh001",
        requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String zone = "sh001";

    @Schema(description = "可选 cloud 平台 Cookie，鉴权失败时由调用方补充",
        requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String cookie;
}
