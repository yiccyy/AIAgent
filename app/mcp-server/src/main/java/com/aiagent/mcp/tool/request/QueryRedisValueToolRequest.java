package com.aiagent.mcp.tool.request;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

/** Redis 只读值查询请求。 */
@Getter
@Setter
public class QueryRedisValueToolRequest {

    @JsonProperty("cluster_id")
    @Schema(description = "Redis 集群 ID", minimum = "1", requiredMode = Schema.RequiredMode.REQUIRED)
    private Integer clusterId;

    @Schema(description = "只读 Redis 命令", allowableValues = {"get", "mget", "hget", "hgetall", "ttl", "exists",
        "type", "lrange", "llen", "smembers", "scard", "zrange", "zscore", "zcard", "ping", "echo", "info",
        "config get", "select"},
        requiredMode = Schema.RequiredMode.REQUIRED)
    private String command;

    @JsonProperty("redis_key")
    @Schema(description = "Redis key；mget 时多个 key 用空格分隔", requiredMode = Schema.RequiredMode.REQUIRED)
    private String redisKey;

    @JsonProperty("app_id")
    @Schema(description = "可选的业务 appid，用于排障上下文",
        requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String appId;

    @JsonProperty("x_authorization_token")
    @Schema(description = "可选的 Redis 平台鉴权 token", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String authorizationToken;
}
