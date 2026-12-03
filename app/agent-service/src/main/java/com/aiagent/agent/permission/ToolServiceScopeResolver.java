package com.aiagent.agent.permission;

import com.aiagent.agent.common.user.UserRequestContext;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** 每个 MCP 工具显式声明服务范围，未知工具和无法解析的范围都不能自动放行。 */
@Component
public class ToolServiceScopeResolver {

    /** 纯时间计算、探测和隔离沙箱不读取服务数据，仍要求可信调用身份。 */
    private static final Set<String> WITHOUT_SERVICE = Set.of(
        "getCurrentTime", "calculateTimeRange", "mcp_service_echo", "sandbox.execute_python");
    private static final Set<String> SINGLE_SERVICE = Set.of(
        "query_log", "query_trace_id_by_condition", "query_moni", "query_moni_http",
        "query_navigator_rate_limit_rules", "query_paladin_config", "query_service_release_history",
        "query_redis_cluster_by_app_id", "search_code", "read_code_file");
    /** 资源归属不能由模型填写的 appid 证明，必须向可信资源目录解析。 */
    private static final Set<String> DIRECTORY_REQUIRED = Set.of(
        "query_redis_value_by_redis_key", "query_app_list_by_tracelog", "findServiceEntry", "rag.search_knowledge");
    private static final Set<String> IDENTITY_FIELDS = Set.of(
        "userId", "user_id", "tenantId", "tenant_id", "cookie", "x_authorization_token", "authorization");
    private final CompanyPermissionClient client;

    /** 资源目录适配器与权限接口共用可信用户身份。 */
    public ToolServiceScopeResolver(CompanyPermissionClient client) {
        this.client = client;
    }

    /** 1、拒绝模型注入身份；2、按显式策略解析实际目标；3、校验完整且有界的服务集合。 */
    public Set<String> resolve(UserRequestContext user, String toolName, JsonNode arguments) {
        if (arguments == null || !arguments.isObject()
            || IDENTITY_FIELDS.stream().anyMatch(arguments::has)) {
            throw new IllegalArgumentException("工具参数不能携带调用身份或鉴权凭证");
        }
        if (WITHOUT_SERVICE.contains(toolName)) {
            return Set.of();
        }
        if (SINGLE_SERVICE.contains(toolName)) {
            return validate(Set.of(requiredId(arguments.get("app_id"))));
        }
        if ("query_log_list_by_tracelog".equals(toolName)) {
            JsonNode ids = arguments.get("app_ids");
            if (ids != null && ids.isArray() && !ids.isEmpty()) {
                Set<String> result = new LinkedHashSet<>();
                ids.forEach(id -> result.add(requiredId(id)));
                return validate(result);
            }
            return resolveDirectory(user, toolName, arguments);
        }
        if (DIRECTORY_REQUIRED.contains(toolName)) {
            return resolveDirectory(user, toolName, arguments);
        }
        throw new PermissionUnavailableException("工具尚未声明服务权限范围");
    }

    /** 目录必须返回完整访问范围；空范围不代表公共资源，避免不确定查询绕过鉴权。 */
    private Set<String> resolveDirectory(UserRequestContext user, String toolName, JsonNode arguments) {
        Set<String> resolved = client.resolveAppIds(user, toolName, arguments.deepCopy());
        if (resolved == null || resolved.isEmpty()) {
            throw new PermissionUnavailableException("无法确定工具实际访问的服务");
        }
        return validate(resolved);
    }

    /** 返回不可变的精确服务集合，单次最多检查一百个目标，与 Trace 工具输入上限保持一致。 */
    private Set<String> validate(Set<String> ids) {
        if (ids.size() > 100 || ids.stream().anyMatch(id -> !PermissionIds.validAppId(id))) {
            throw new IllegalArgumentException("工具服务范围不合法或超过上限");
        }
        return Set.copyOf(ids);
    }

    /** 不做字符串强制转换或裁剪，确保被检查的标识与实际发送给工具的标识完全一致。 */
    private String requiredId(JsonNode value) {
        if (value == null || !value.isTextual() || !PermissionIds.validAppId(value.asText())) {
            throw new IllegalArgumentException("工具缺少有效的 appid");
        }
        return value.asText();
    }
}
