package com.aiagent.mcp.tool;

import com.aiagent.mcp.client.DevopsMcpClient;
import com.aiagent.mcp.tool.constant.McpToolResultFactory;
import com.aiagent.mcp.tool.request.QueryRedisValueToolRequest;
import com.aiagent.mcp.tool.specification.McpToolHandler;
import com.aiagent.mcp.tool.validation.DevopsToolValidation;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.Map;

/** 查询 Redis 缓存值，只允许执行只读命令。 */
@Component
@RequiredArgsConstructor
public class QueryRedisValueTool implements McpToolHandler<QueryRedisValueToolRequest> {

    private static final Set<String> READONLY_COMMANDS = Set.of("get", "mget", "hget", "hgetall", "ttl", "exists",
        "type", "lrange", "llen", "smembers", "scard", "zrange", "zscore", "zcard", "ping", "echo", "info",
        "config get", "select");

    private final DevopsMcpClient client;

    @Override
    public String getToolName() {
        return "query_redis_value_by_redis_key";
    }

    @Override
    public String getToolDescription() {
        return "按 Redis 集群、key 和只读命令查询缓存值，用于确认缓存存在性、内容和 TTL。";
    }

    @Override
    public Class<QueryRedisValueToolRequest> getRequestType() {
        return QueryRedisValueToolRequest.class;
    }

    /**
     * 执行步骤：1、校验集群、key 和只读命令；2、调用 Redis 平台；3、返回平台查询内容。
     */
    @Override
    public Map<String, Object> execute(QueryRedisValueToolRequest request) {
        if (request.getClusterId() == null || request.getClusterId() < 1) {
            throw new IllegalArgumentException("cluster_id 必须大于等于 1");
        }
        String command = DevopsToolValidation.requiredText(request.getCommand(), "command").toLowerCase();
        if (!READONLY_COMMANDS.contains(command)) {
            throw new IllegalArgumentException("当前不支持执行此 Redis 命令: " + command);
        }
        // 对齐 Python Mock：ping、info 等命令允许空 key，mget 等命令交由执行阶段校验。
        String redisKey = request.getRedisKey() == null ? "" : request.getRedisKey().trim();
        return McpToolResultFactory.success(client.queryRedisValue(request.getClusterId(), command, redisKey,
            request.getAuthorizationToken()));
    }
}
