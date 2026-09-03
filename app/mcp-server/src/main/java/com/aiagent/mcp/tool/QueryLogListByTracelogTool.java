package com.aiagent.mcp.tool;

import com.aiagent.mcp.client.DevopsMcpClient;
import com.aiagent.mcp.tool.constant.McpToolResultFactory;
import com.aiagent.mcp.tool.request.QueryTraceLogListToolRequest;
import com.aiagent.mcp.tool.specification.McpToolHandler;
import com.aiagent.mcp.tool.validation.DevopsToolValidation;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/** 查询 trace 关联的完整链路日志。 */
@Component
@RequiredArgsConstructor
public class QueryLogListByTracelogTool implements McpToolHandler<QueryTraceLogListToolRequest> {

    private final DevopsMcpClient client;

    @Override
    public String getToolName() {
        return "query_log_list_by_tracelog";
    }

    @Override
    public String getToolDescription() {
        return "查询某个 traceId 相关的完整链路日志，可按 appid 和日志条件缩小范围。";
    }

    @Override
    public Class<QueryTraceLogListToolRequest> getRequestType() {
        return QueryTraceLogListToolRequest.class;
    }

    /**
     * 执行步骤：1、校验 traceId 和应用过滤；2、查询完整链路日志；
     * 3、返回结构化链路结果。
     */
    @Override
    public Map<String, Object> execute(QueryTraceLogListToolRequest request) {
        String traceId = DevopsToolValidation.requiredText(request.getTraceId(), "trace_id");
        List<String> appIds = DevopsToolValidation.textList(request.getAppIds(), "app_ids", 100);
        var result = client.queryTraceLogs(traceId, appIds, request.getQuery());
        return result == null || result.path("data").path("logs").isEmpty()
            ? McpToolResultFactory.noData() : McpToolResultFactory.success(result);
    }
}
