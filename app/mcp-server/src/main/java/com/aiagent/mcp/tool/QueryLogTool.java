package com.aiagent.mcp.tool;

import com.aiagent.mcp.client.DevopsMcpClient;
import com.aiagent.mcp.tool.constant.McpToolResultFactory;
import com.aiagent.mcp.tool.request.QueryLogToolRequest;
import com.aiagent.mcp.tool.specification.McpToolHandler;
import com.aiagent.mcp.tool.validation.DevopsToolValidation;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

/** 查询日志平台中的单个应用日志。 */
@Component
@RequiredArgsConstructor
public class QueryLogTool implements McpToolHandler<QueryLogToolRequest> {

    private final DevopsMcpClient client;

    @Override
    public String getToolName() {
        return "query_log";
    }

    @Override
    public String getToolDescription() {
        return "查询单个 appid 在日志平台中的日志，支持按错误、traceId、path、"
            + "用户和主机等字段过滤。";
    }

    @Override
    public Class<QueryLogToolRequest> getRequestType() {
        return QueryLogToolRequest.class;
    }

    /**
     * 执行步骤：1、校验查询条件和时间；2、规范环境及分页；
     * 3、调用日志平台并封装结果。
     */
    @Override
    public Map<String, Object> execute(QueryLogToolRequest request) {
        normalize(request);
        return McpToolResultFactory.success(client.queryLog(request, request.getEnv()));
    }

    private void normalize(QueryLogToolRequest request) {
        request.setQuery(DevopsToolValidation.requiredText(request.getQuery(), "query"));
        request.setAppId(DevopsToolValidation.requiredText(request.getAppId(), "app_id"));
        request.setEnv(DevopsToolValidation.env(request.getEnv(), "prod"));
        request.setFromTime(DevopsToolValidation.logTime(request.getFromTime(), "from_time"));
        request.setToTime(DevopsToolValidation.logTime(request.getToTime(), "to_time"));
        request.setPage(DevopsToolValidation.page(request.getPage(), "page", 1, Integer.MAX_VALUE));
        request.setPageSize(DevopsToolValidation.page(request.getPageSize(), "page_size", 50, 200));
    }
}
