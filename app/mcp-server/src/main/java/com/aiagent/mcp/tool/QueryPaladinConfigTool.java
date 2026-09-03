package com.aiagent.mcp.tool;

import com.aiagent.mcp.client.DevopsMcpClient;
import com.aiagent.mcp.tool.constant.McpToolResultFactory;
import com.aiagent.mcp.tool.request.QueryPaladinConfigToolRequest;
import com.aiagent.mcp.tool.specification.McpToolHandler;
import com.aiagent.mcp.tool.validation.DevopsToolValidation;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

/** 查询 Paladin 配置中心的发布信息。 */
@Component
@RequiredArgsConstructor
public class QueryPaladinConfigTool implements McpToolHandler<QueryPaladinConfigToolRequest> {

    private final DevopsMcpClient client;

    @Override
    public String getToolName() {
        return "query_paladin_config";
    }

    @Override
    public String getToolDescription() {
        return "按 appid 查询 Paladin 配置发布人、内容、diff、发布状态和机房信息。";
    }

    @Override
    public Class<QueryPaladinConfigToolRequest> getRequestType() {
        return QueryPaladinConfigToolRequest.class;
    }

    /**
     * 执行步骤：1、校验应用、环境和机房；2、透传调用方 Cookie；3、返回配置发布信息。
     */
    @Override
    public Map<String, Object> execute(QueryPaladinConfigToolRequest request) {
        String appId = DevopsToolValidation.requiredText(request.getAppId(), "app_id");
        String env = DevopsToolValidation.env(request.getEnv(), null);
        String zone = DevopsToolValidation.zone(request.getZone(), "sh001");
        var result = client.queryPaladinConfig(appId, env, zone, request.getCookie());
        return result == null || result.path("data").isEmpty()
            ? McpToolResultFactory.noData() : McpToolResultFactory.success(result);
    }
}
