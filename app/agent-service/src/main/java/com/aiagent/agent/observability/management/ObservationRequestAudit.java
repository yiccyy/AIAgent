package com.aiagent.agent.observability.management;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/** 服务端请求编号与规范参数摘要：不读取 Cookie、密码、CSRF 或请求正文。 */
public final class ObservationRequestAudit {
    private static final String REQUEST_ID = ObservationRequestAudit.class.getName() + ".requestId";
    private static final Set<String> QUERY_KEYS = Set.of("from", "to", "mode", "status", "outcome", "errorClass",
        "size", "cursor", "kind", "batchNo", "metric", "step", "purpose", "provider", "model",
        "source", "sourceStatus", "timeField", "toolName", "focusId", "executionOnly");

    private ObservationRequestAudit() { }

    /** 不信任浏览器指定的编号，请求和异常处理共用同一个服务端 UUID。 */
    public static String requestId(HttpServletRequest request) {
        Object current = request.getAttribute(REQUEST_ID);
        if (current instanceof String value) {
            return value;
        }
        String created = UUID.randomUUID().toString();
        request.setAttribute(REQUEST_ID, created);
        return created;
    }

    /** 参数按键和值排序并先摘要各值，禁止敏感参数或原文进入审计目标。 */
    public static String target(HttpServletRequest request) {
        TreeMap<String, List<String>> parameters = new TreeMap<>();
        request.getParameterMap().forEach((key, values) -> {
            if (QUERY_KEYS.contains(key)) {
                parameters.put(key, Arrays.stream(values).map(ObservationCrypto::hash).sorted().toList());
            }
        });
        return ObservationCrypto.hash(request.getMethod() + "|" + request.getRequestURI() + "|" + parameters);
    }

    /** 审计保留有限失败分类，不保存异常消息和输入正文。 */
    public static String result(int status) {
        return switch (status) {
            case 400 -> "INVALID";
            case 401 -> "UNAUTHENTICATED";
            case 403 -> "FORBIDDEN";
            case 404 -> "NOT_FOUND";
            case 409 -> "VERSION_CONFLICT";
            case 429 -> "RATE_LIMITED";
            case 504 -> "TIMEOUT";
            default -> "UNAVAILABLE";
        };
    }
}
