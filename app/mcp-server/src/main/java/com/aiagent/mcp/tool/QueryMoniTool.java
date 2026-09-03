package com.aiagent.mcp.tool;

import com.aiagent.mcp.client.DevopsMcpClient;
import com.aiagent.mcp.tool.constant.McpToolResultFactory;
import com.aiagent.mcp.tool.request.QueryMoniToolRequest;
import com.aiagent.mcp.tool.specification.McpToolHandler;
import com.aiagent.mcp.tool.validation.DevopsToolValidation;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** 查询 Moni/Grafana 的 gRPC 请求指标。 */
@Component
@RequiredArgsConstructor
public class QueryMoniTool implements McpToolHandler<QueryMoniToolRequest> {

    private static final Set<String> GROUP_BY_FIELDS = Set.of("app", "app_group", "app_type", "bu", "caller", "cluster",
        "color", "container_id", "env", "identity", "instance", "instance_name", "job", "le", "path", "pod_name",
        "product", "region", "revision", "code", "zone", "method");

    private final DevopsMcpClient client;

    @Override
    public String getToolName() {
        return "query_moni";
    }

    @Override
    public String getToolDescription() {
        return "查询 gRPC 请求量、错误码、调用方、方法或实例维度的 Moni 指标。";
    }

    @Override
    public Class<QueryMoniToolRequest> getRequestType() {
        return QueryMoniToolRequest.class;
    }

    /**
     * 执行步骤：1、校验时间、环境和分组；2、构造 Prometheus 条件；
     * 3、请求 Moni 并返回原始指标结果。
     */
    @Override
    public Map<String, Object> execute(QueryMoniToolRequest request) {
        normalize(request);
        return McpToolResultFactory.success(client.queryMoni(request));
    }

    private void normalize(QueryMoniToolRequest request) {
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
