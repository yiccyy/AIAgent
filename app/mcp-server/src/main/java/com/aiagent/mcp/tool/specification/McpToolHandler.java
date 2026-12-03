package com.aiagent.mcp.tool.specification;

import java.util.Map;

/**
 * MCP 工具统一处理接口，工具只声明协议信息和业务执行逻辑。
 *
 * @param <T> 工具请求类型
 */
public interface McpToolHandler<T> {

    /** 返回向模型公开的稳定工具名称。 */
    String getToolName();

    /** 返回工具用途和调用时机说明。 */
    String getToolDescription();

    /** 返回工具请求类型，统一工厂根据该类型生成输入 Schema 并转换参数。 */
    Class<T> getRequestType();

    /** 执行工具业务并返回统一结果信封。 */
    Map<String, Object> execute(T request);

    /**
     * 执行需要 Harness 元数据的工具；普通工具默认忽略元数据并复用原入口。
     * 这样幂等键等系统字段无需暴露给模型生成。
     */
    default Map<String, Object> execute(T request, Map<String, Object> metadata) {
        return execute(request);
    }
}
