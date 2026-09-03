package com.aiagent.mcp.tool;

import com.aiagent.mcp.client.DevopsMcpClient;
import com.aiagent.mcp.tool.constant.McpToolResultFactory;
import com.aiagent.mcp.tool.request.QueryServiceReleaseHistoryToolRequest;
import com.aiagent.mcp.tool.specification.McpToolHandler;
import com.aiagent.mcp.tool.validation.DevopsToolValidation;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

/** 查询服务发布记录和实例健康状态。 */
@Component
@RequiredArgsConstructor
public class QueryServiceReleaseHistoryTool implements McpToolHandler<QueryServiceReleaseHistoryToolRequest> {

    private final DevopsMcpClient client;

    @Override
    public String getToolName() {
        return "query_service_release_history";
    }

    @Override
    public String getToolDescription() {
        return "查询指定服务在环境或染色通道中的发布记录与实例健康状态。";
    }

    @Override
    public Class<QueryServiceReleaseHistoryToolRequest> getRequestType() {
        return QueryServiceReleaseHistoryToolRequest.class;
    }

    /** 执行步骤：1、校验服务、环境和时间窗口；2、调用发布平台；3、返回发布证据。 */
    @Override
    public Map<String, Object> execute(QueryServiceReleaseHistoryToolRequest request) {
        request.setAppId(DevopsToolValidation.requiredText(request.getAppId(), "app_id"));
        request.setEnv(DevopsToolValidation.env(request.getEnv(), "uat"));
        request.setColor(request.getColor() == null ? "" : request.getColor().trim());
        request.setFromTime(DevopsToolValidation.logTime(request.getFromTime(), "from_time"));
        request.setToTime(DevopsToolValidation.logTime(request.getToTime(), "to_time"));
        return McpToolResultFactory.success(client.queryReleaseHistory(request));
    }
}
