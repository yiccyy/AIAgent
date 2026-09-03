package com.aiagent.mcp.tool.request;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

/** Redis 集群查询请求。 */
@Getter
@Setter
public class QueryRedisClusterToolRequest {

    @JsonProperty("app_id")
    @Schema(description = "应用 appid", requiredMode = Schema.RequiredMode.REQUIRED)
    private String appId;

    @JsonProperty("x_authorization_token")
    @Schema(description = "可选的 Redis 平台鉴权 token", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String authorizationToken;
}
