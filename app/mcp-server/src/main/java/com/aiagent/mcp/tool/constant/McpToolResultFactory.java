package com.aiagent.mcp.tool.constant;

import java.util.LinkedHashMap;
import java.util.Map;

/** 统一构造 MCP 工具结果，保证所有排障工具遵循同一结果信封。 */
public final class McpToolResultFactory {

    private McpToolResultFactory() {
    }

    /** 返回成功结果；结果对象允许是 JSON 节点、数组或普通 Java 对象。 */
    public static Map<String, Object> success(Object result) {
        return envelope(ToolResultConstants.SUCCESS, ToolResultConstants.EXECUTION_SUCCEEDED, result);
    }

    /** 返回成功但无数据结果，避免把 没有命中 误报成工具故障。 */
    public static Map<String, Object> noData() {
        return envelope(ToolResultConstants.SUCCESS_NO_DATA, ToolResultConstants.NO_DATA, Map.of());
    }

    /** 返回带查询元数据的无命中结果，便于模型调整关键词而不是重复相同搜索。 */
    public static Map<String, Object> noData(Object result) {
        return envelope(ToolResultConstants.SUCCESS_NO_DATA, ToolResultConstants.NO_DATA, result);
    }

    private static Map<String, Object> envelope(String status, String description, Object result) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("status", status);
        envelope.put("description", description);
        envelope.put("result", result);
        return envelope;
    }
}
