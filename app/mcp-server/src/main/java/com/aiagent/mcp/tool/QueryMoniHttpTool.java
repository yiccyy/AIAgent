package com.aiagent.mcp.tool;

import com.aiagent.mcp.client.DevopsMcpClient;
import com.aiagent.mcp.tool.constant.McpToolResultFactory;
import com.aiagent.mcp.tool.request.QueryMoniHttpToolRequest;
import com.aiagent.mcp.tool.specification.McpToolHandler;
import com.aiagent.mcp.tool.validation.DevopsToolValidation;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** 查询 Moni/Grafana 的 HTTP 请求指标。 */
@Component
@RequiredArgsConstructor
public class QueryMoniHttpTool implements McpToolHandler<QueryMoniHttpToolRequest> {

    private static final Set<String> GROUP_BY_FIELDS = Set.of("app", "app_group", "app_type", "bu", "caller", "cluster",
        "color", "container_id", "env", "identity", "instance", "instance_name", "job", "le", "path", "pod_name",
        "product", "region", "revision", "code", "zone", "method");

    private final DevopsMcpClient client;

    @Override
    public String getToolName() {
        return "query_moni_http";
    }

    @Override
    public String getToolDescription() {
        return "查询 HTTP 请求量、状态码、path、调用方、机房或实例维度的 Moni 指标。";
    }

    @Override
    public Class<QueryMoniHttpToolRequest> getRequestType() {
        return QueryMoniHttpToolRequest.class;
    }

    /**
     * 执行步骤：1、校验时间、环境和分组；2、构造 HTTP 指标查询；
     * 3、请求 Moni 并返回结果。
     */
    @Override
    public Map<String, Object> execute(QueryMoniHttpToolRequest request) {
        normalize(request);
        return McpToolResultFactory.success(client.queryMoniHttp(request));
    }

    private void normalize(QueryMoniHttpToolRequest request) {
        request.setStartTime(DevopsToolValidation.moniTime(request.getStartTime(), "start_time"));
        request.setEndTime(DevopsToolValidation.moniTime(request.getEndTime(), "end_time"));
        request.setAppId(DevopsToolValidation.requiredText(request.getAppId(), "app_id"));
        request.setEnv(DevopsToolValidation.env(request.getEnv(), "prod"));
        request.setZone(request.getZone() == null ? null : DevopsToolValidation.zone(request.getZone(), null));
        request.setGroupBy(validateGroupBy(request.getGroupBy()));
        request.setMaxDataPoints(DevopsToolValidation.page(request.getMaxDataPoints(), "max_data_points", 20, 200));
    }

    private List<String> validateGroupBy(List<String> groupBy) {
        List<String> normalized = DevopsToolValidation.textList(groupBy, "group_by", 10);
        normalized.forEach(field -> {
            if (!GROUP_BY_FIELDS.contains(field)) {
                throw new IllegalArgumentException("group_by 不支持字段: " + field);
            }
        });
        return normalized;
    }
}
