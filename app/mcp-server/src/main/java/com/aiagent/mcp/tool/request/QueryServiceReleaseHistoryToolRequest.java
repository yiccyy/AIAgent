package com.aiagent.mcp.tool.request;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

/** 服务发布记录查询请求。 */
@Getter
@Setter
public class QueryServiceReleaseHistoryToolRequest {

    @JsonProperty("app_id")
    @Schema(description = "服务 appid", requiredMode = Schema.RequiredMode.REQUIRED)
    private String appId;

    @Schema(description = "查询环境", allowableValues = {"uat", "pre", "prod"}, defaultValue = "uat",
        requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String env = "uat";

    @Schema(description = "可选染色标识，空字符串表示全部通道", defaultValue = "",
        requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String color = "";

    @JsonProperty("from_time")
    @Schema(description = "开始时间，支持 now-15m 或 yyyy-MM-dd HH:mm:ss",
        requiredMode = Schema.RequiredMode.REQUIRED)
    private String fromTime;

    @JsonProperty("to_time")
    @Schema(description = "结束时间，支持 now 或 yyyy-MM-dd HH:mm:ss",
        requiredMode = Schema.RequiredMode.REQUIRED)
    private String toTime;
}
