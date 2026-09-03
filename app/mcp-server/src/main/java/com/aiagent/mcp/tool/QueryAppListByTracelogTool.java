package com.aiagent.mcp.tool;

import com.aiagent.mcp.client.DevopsMcpClient;
import com.aiagent.mcp.tool.constant.McpToolResultFactory;
import com.aiagent.mcp.tool.request.QueryTraceAppListToolRequest;
import com.aiagent.mcp.tool.specification.McpToolHandler;
import com.aiagent.mcp.tool.validation.DevopsToolValidation;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

/** 查询 trace 关联的应用列表。 */
@Component
@RequiredArgsConstructor
public class QueryAppListByTracelogTool implements McpToolHandler<QueryTraceAppListToolRequest> {

    private final DevopsMcpClient client;

    @Override
    public String getToolName() {
        return "query_app_list_by_tracelog";
    }

    @Override
    public String getToolDescription() {
        return "根据 traceId 查询该链路采集到日志的 appid 列表，先确定上下游服务范围。";
    }

    @Override
    public Class<QueryTraceAppListToolRequest> getRequestType() {
        return QueryTraceAppListToolRequest.class;
    }

    /** 执行步骤：1、校验 traceId；2、查询关联应用；3、无关联应用时返回成功无数据。 */
    @Override
    public Map<String, Object> execute(QueryTraceAppListToolRequest request) {
        String traceId = DevopsToolValidation.requiredText(request.getTraceId(), "trace_id");
        var result = client.queryTraceApps(traceId);
        return result == null || result.path("data").path("appData").isEmpty()
            ? McpToolResultFactory.noData() : McpToolResultFactory.success(result);
    }
}
