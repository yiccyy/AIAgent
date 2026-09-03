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

/**
 * RAG 检索 MCP 工具，只暴露检索能力，不暴露知识库管理和索引操作。
 */
@Component
@RequiredArgsConstructor
public class RagSearchTool implements McpToolHandler<RagSearchToolRequest> {

    private static final String TOOL_NAME = "rag.search_knowledge";
    private static final String TOOL_DESCRIPTION = "搜索排障知识库并返回带来源引用的结果";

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
        // knowledgeBaseId 不是用户 ID，而是决定本次检索落在哪个知识域的逻辑路由键。
        String knowledgeBaseId = requiredText(request.getKnowledgeBaseId(), "knowledgeBaseId");
        JsonNode result = ragServiceClient.search(query, knowledgeBaseId, request.getTopK());
        boolean noData = result == null || !result.has("items") || result.get("items").isEmpty();
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("status", noData ? ToolResultConstants.SUCCESS_NO_DATA : ToolResultConstants.SUCCESS);
        envelope.put("description", noData ? ToolResultConstants.NO_DATA : ToolResultConstants.EXECUTION_SUCCEEDED);
        envelope.put("result", noData ? Map.of() : result);
        return envelope;
    }

    private String requiredText(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " 不能为空");
        }
        return value;
    }
}
