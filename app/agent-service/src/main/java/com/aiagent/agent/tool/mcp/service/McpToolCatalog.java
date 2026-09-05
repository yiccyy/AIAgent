package com.aiagent.agent.tool.mcp.service;

import com.aiagent.agent.tool.api.ToolCatalog;
import com.aiagent.agent.tool.model.ToolDefinition;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** MCP 工具目录，只负责发现和返回外部工具定义，不承载 Agent 主循环策略。 */
@Component
@RequiredArgsConstructor
public class McpToolCatalog implements ToolCatalog {

    private final McpToolService mcpToolService;

    /** 从 MCP 本地快照读取当前可用工具定义。 */
    @Override
    public List<ToolDefinition> listAvailableTools() {
        return mcpToolService.listAvailableTools();
    }
}
