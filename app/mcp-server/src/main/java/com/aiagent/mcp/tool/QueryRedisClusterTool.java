package com.aiagent.mcp.tool;

import com.aiagent.mcp.client.DevopsMcpClient;
import com.aiagent.mcp.tool.constant.McpToolResultFactory;
import com.aiagent.mcp.tool.request.QueryRedisClusterToolRequest;
import com.aiagent.mcp.tool.specification.McpToolHandler;
import com.aiagent.mcp.tool.validation.DevopsToolValidation;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

/** 根据应用查询关联的 Redis 集群。 */
@Component
@RequiredArgsConstructor
public class QueryRedisClusterTool implements McpToolHandler<QueryRedisClusterToolRequest> {

    private final DevopsMcpClient client;

    @Override
    public String getToolName() {
        return "query_redis_cluster_by_app_id";
    }

    @Override
    public String getToolDescription() {
        return "根据 appid 查询关联的 Redis 集群列表，获取 cluster_id 后再查询缓存值。";
    }

    @Override
    public Class<QueryRedisClusterToolRequest> getRequestType() {
        return QueryRedisClusterToolRequest.class;
    }

    /** 校验应用后查询集群；鉴权 token 只沿请求传递，不保存到业务状态。 */
    @Override
    public Map<String, Object> execute(QueryRedisClusterToolRequest request) {
        String appId = DevopsToolValidation.requiredText(request.getAppId(), "app_id");
        var result = client.queryRedisClusters(appId, request.getAuthorizationToken());
        return result.isEmpty() ? McpToolResultFactory.noData() : McpToolResultFactory.success(result);
    }
}
