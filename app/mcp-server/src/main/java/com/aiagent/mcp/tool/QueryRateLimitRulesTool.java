package com.aiagent.mcp.tool;

import com.aiagent.mcp.client.DevopsMcpClient;
import com.aiagent.mcp.tool.constant.McpToolResultFactory;
import com.aiagent.mcp.tool.request.QueryRateLimitRulesToolRequest;
import com.aiagent.mcp.tool.specification.McpToolHandler;
import com.aiagent.mcp.tool.validation.DevopsToolValidation;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

/** 查询 Navigator 指定应用和机房的限流规则。 */
@Component
@RequiredArgsConstructor
public class QueryRateLimitRulesTool implements McpToolHandler<QueryRateLimitRulesToolRequest> {

    private final DevopsMcpClient client;

    @Override
    public String getToolName() {
        return "query_navigator_rate_limit_rules";
    }

    @Override
    public String getToolDescription() {
        return "查询指定 appid 在指定机房的限流规则、阈值、发布状态和调用方配置。";
    }

    @Override
    public Class<QueryRateLimitRulesToolRequest> getRequestType() {
        return QueryRateLimitRulesToolRequest.class;
    }

    /** 执行步骤：1、校验应用和机房；2、按接口补查规则详情；3、返回规则数组。 */
    @Override
    public Map<String, Object> execute(QueryRateLimitRulesToolRequest request) {
        String appId = DevopsToolValidation.requiredText(request.getAppId(), "app_id");
        String zone = DevopsToolValidation.zone(request.getZone(), null);
        var result = client.queryRateLimitRules(appId, zone);
        return result.isEmpty() ? McpToolResultFactory.noData() : McpToolResultFactory.success(result);
    }
}
