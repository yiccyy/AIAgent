package com.aiagent.mcp.client;

import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;

/**
 * MCP 同步调用的可信上游身份作用域。
 * 入口只允许可信 Agent/网关访问；身份元数据不是对公网客户端的认证凭证。
 * 作用域随同步调用关闭并恢复，禁止线程池复用时串用户。
 */
public final class McpUserContext implements AutoCloseable {

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9._:@-]{1,64}");
    private static final ThreadLocal<Map<String, String>> CURRENT = new ThreadLocal<>();
    private final Map<String, String> previous;

    /** 保存上一个作用域，支持同步嵌套调用并在结束时恢复。 */
    private McpUserContext(Map<String, String> identity) {
        previous = CURRENT.get();
        CURRENT.set(identity);
    }

    /** 只从服务端元数据绑定身份，业务工具参数不能覆盖用户或租户。 */
    public static McpUserContext open(Map<String, Object> metadata) {
        return new McpUserContext(Map.of("tenantId", required(metadata, "tenantId"),
            "userId", required(metadata, "userId")));
    }

    /** 幂等执行摘要绑定用户，防止相同幂等键跨用户复用已有结果。 */
    public static Map<String, Object> scopedArguments(Map<String, Object> arguments) {
        Map<String, String> identity = CURRENT.get();
        if (identity == null) {
            throw new IllegalStateException("MCP 调用缺少可信身份作用域");
        }
        return Map.of("identity", identity, "arguments", arguments);
    }

    /** 统一传递可信网关身份，避免配置中的共享 Cookie 或模型 Token 把调用切换成另一个账号。 */
    public static void applyHeaders(HttpHeaders headers) {
        Map<String, String> identity = CURRENT.get();
        if (identity != null) {
            headers.remove(HttpHeaders.COOKIE);
            headers.remove(HttpHeaders.AUTHORIZATION);
            headers.remove("x-authorization-token");
            headers.set("X-Tenant-Id", identity.get("tenantId"));
            headers.set("X-User-Id", identity.get("userId"));
        }
    }

    /** 入口拒绝缺失或非法身份，不能默认降级成系统账号。 */
    private static String required(Map<String, Object> metadata, String key) {
        Object value = metadata == null ? null : metadata.get(key);
        if (!(value instanceof String text) || !ID.matcher(text).matches()) {
            throw new IllegalArgumentException("MCP 调用缺少可信用户身份");
        }
        return text;
    }

    /** 必须在同步 handler 返回时关闭，数据库或其他专用线程不依赖该线程变量。 */
    @Override
    public void close() {
        if (previous == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(previous);
        }
    }
}
