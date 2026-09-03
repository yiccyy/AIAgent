package com.aiagent.mcp.tool.request;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

/** trace 完整日志查询请求。 */
@Getter
@Setter
public class QueryTraceLogListToolRequest {

    @JsonProperty("trace_id")
    @Schema(description = "链路追踪 id / traceId", requiredMode = Schema.RequiredMode.REQUIRED)
    private String traceId;

    @JsonProperty("app_ids")
    @ArraySchema(maxItems = 100, arraySchema = @Schema(description = "可选的应用 appid 过滤列表",
        requiredMode = Schema.RequiredMode.NOT_REQUIRED),
        items = @Schema(minLength = 1))
    private List<String> appIds = new ArrayList<>();

    @Schema(description = "可选日志过滤条件，语法同 query_log",
        requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String query;
}
