package com.aiagent.mcp.tool;

import com.aiagent.mcp.client.RagServiceClient;
import com.aiagent.mcp.tool.request.RagSearchToolRequest;
import com.aiagent.mcp.tool.specification.McpToolHandler;
import com.aiagent.mcp.tool.constant.ToolResultConstants;

import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * RAG 检索 MCP 工具，只暴露检索能力，不暴露知识库管理和索引操作。
 */
@Component
@RequiredArgsConstructor
public class RagSearchTool implements McpToolHandler<RagSearchToolRequest> {

    private static final String TOOL_NAME = "rag.search_knowledge";
    private static final String TOOL_DESCRIPTION = "搜索知识库并返回带来源引用的结果";

    /** 调用 rag-service 获取检索结果。 */
    private final RagServiceClient ragServiceClient;

    @Override
    public String getToolName() {
        return TOOL_NAME;
    }

    @Override
    public String getToolDescription() {
        return TOOL_DESCRIPTION;
    }

    @Override
    public Class<RagSearchToolRequest> getRequestType() {
        return RagSearchToolRequest.class;
    }

    /** 将模型检索请求转发给 rag-service，并保留结果引用供 Agent 作为排障证据。 */
    @Override
    public Map<String, Object> execute(RagSearchToolRequest request) {
        String query = requiredText(request.getQuery(), "query");
        // 知识库由 MCP 服务端配置注入，避免把内部路由标识泄漏给模型和用户。
        JsonNode result = ragServiceClient.search(query, request.getTopK());
        boolean noData = result == null || !result.has("items") || result.get("items").isEmpty();
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("status", noData ? ToolResultConstants.SUCCESS_NO_DATA : ToolResultConstants.SUCCESS);
        envelope.put("description", noData ? ToolResultConstants.NO_DATA : ToolResultConstants.EXECUTION_SUCCEEDED);
        envelope.put("result", noData ? Map.of() : hideInternalFields(result));
        return envelope;
    }

    /** 移除知识库路由标识，避免内部配置通过工具结果反向暴露给模型和用户。 */
    private JsonNode hideInternalFields(JsonNode result) {
        if (result == null || !result.isObject()) {
            return result;
        }
        ObjectNode sanitized = (ObjectNode) result.deepCopy();
        sanitized.remove("knowledgeBaseId");
        return sanitized;
    }

    private String requiredText(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " 不能为空");
        }
        return value;
    }
}
