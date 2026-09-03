package com.aiagent.mcp.tool;

import com.aiagent.mcp.client.DevopsMcpClient;
import com.aiagent.mcp.tool.constant.McpToolResultFactory;
import com.aiagent.mcp.tool.request.QueryLogToolRequest;
import com.aiagent.mcp.tool.specification.McpToolHandler;
import com.aiagent.mcp.tool.validation.DevopsToolValidation;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

/** 根据日志条件查询 traceId 列表。 */
@Component
@RequiredArgsConstructor
public class QueryTraceIdByConditionTool implements McpToolHandler<QueryLogToolRequest> {

    private final DevopsMcpClient client;

    @Override
    public String getToolName() {
        return "query_trace_id_by_condition";
    }

    @Override
    public String getToolDescription() {
        return "根据日志条件查询 traceId 列表，便于继续追踪跨服务调用链路。";
    }

    @Override
    public Class<QueryLogToolRequest> getRequestType() {
        return QueryLogToolRequest.class;
    }

    /** 复用日志工具的参数边界，再请求 traceId 专用查询结果。 */
    @Override
    public Map<String, Object> execute(QueryLogToolRequest request) {
        normalize(request);
        return McpToolResultFactory.success(client.queryTraceIds(request, request.getEnv()));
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
