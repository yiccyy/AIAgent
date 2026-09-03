package com.aiagent.mcp.tool.request;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

/** 日志查询和 traceId 条件查询共用的请求参数。 */
@Getter
@Setter
public class QueryLogToolRequest {

    @Schema(description = "日志过滤条件，例如 log.level = 'ERROR'",
        requiredMode = Schema.RequiredMode.REQUIRED)
    private String query;

    @JsonProperty("app_id")
    @Schema(description = "服务 appid 或应用日志名称", requiredMode = Schema.RequiredMode.REQUIRED)
    private String appId;

    @Schema(description = "环境，对应日志字段 host.deploy_env", allowableValues = {"uat", "pre", "prod"},
        defaultValue = "prod", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String env = "prod";

    @JsonProperty("from_time")
    @Schema(description = "开始时间，支持 now-15m 或 yyyy-MM-dd HH:mm:ss",
        requiredMode = Schema.RequiredMode.REQUIRED)
    private String fromTime;

    @JsonProperty("to_time")
    @Schema(description = "结束时间，支持 now 或 yyyy-MM-dd HH:mm:ss",
        requiredMode = Schema.RequiredMode.REQUIRED)
    private String toTime;

    @Schema(description = "页码，从 1 开始", minimum = "1", defaultValue = "1",
        requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private Integer page = 1;

    @JsonProperty("page_size")
    @Schema(description = "每页数量，最大 200", minimum = "1", maximum = "200", defaultValue = "50",
        requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private Integer pageSize = 50;
}
