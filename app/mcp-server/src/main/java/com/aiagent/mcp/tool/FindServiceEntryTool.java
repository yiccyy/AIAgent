package com.aiagent.mcp.tool;

import com.aiagent.mcp.client.RagServiceClient;
import com.aiagent.mcp.tool.request.FindServiceEntryToolRequest;
import com.aiagent.mcp.tool.specification.McpToolHandler;
import com.aiagent.mcp.tool.constant.ToolResultConstants;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * 入口服务定位 MCP 工具，把用户现象转换为可供实时工具使用的 appId 候选。
 */
@Component
@RequiredArgsConstructor
public class FindServiceEntryTool implements McpToolHandler<FindServiceEntryToolRequest> {

    private static final String TOOL_NAME = "findServiceEntry";
    private static final String TOOL_DESCRIPTION = "根据用户问题现象定位相关入口服务，为后续排查提供服务候选。";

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
    public Class<FindServiceEntryToolRequest> getRequestType() {
        return FindServiceEntryToolRequest.class;
    }

    /**
     * 执行步骤：
     * 1、读取问题现象和补充线索；
     * 2、调用 RAG 专用检索；
     * 3、根据候选数量返回成功或无数据状态。
     */
    @Override
    public Map<String, Object> execute(FindServiceEntryToolRequest request) {
        String problemDescription = request.getProblemDescription();
        if (problemDescription == null || problemDescription.isBlank()) {
            throw new IllegalArgumentException("problemDescription 不能为空");
        }
        List<String> clues = request.getClues() == null ? List.of() : List.copyOf(request.getClues());
        JsonNode result = ragServiceClient.findServiceEntry(problemDescription, clues);
        boolean noData = result == null || !result.hasNonNull("recommendedService");
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("status", noData ? ToolResultConstants.SUCCESS_NO_DATA : ToolResultConstants.SUCCESS);
        envelope.put("description", noData ? "未找到可用的入口服务候选" : "已找到入口服务候选");
        envelope.put("result", noData ? Map.of() : result);
        return envelope;
    }
}
