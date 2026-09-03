package com.aiagent.mcp.tool.request;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

/** trace 关联应用查询请求。 */
@Getter
@Setter
public class QueryTraceAppListToolRequest {

    @JsonProperty("trace_id")
    @Schema(description = "链路追踪 id / traceId", requiredMode = Schema.RequiredMode.REQUIRED)
    private String traceId;
}
