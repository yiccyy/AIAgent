package com.aiagent.agent.tool.mcp.model;

import com.aiagent.agent.tool.api.ToolInvocationTarget;
import com.aiagent.agent.tool.model.ToolDefinition;

import java.util.Objects;

/** MCP 工具定义与实际调用目标的不可变绑定。 */
public final class McpToolEntry {

    private final ToolDefinition definition;
    private final ToolInvocationTarget target;

    public McpToolEntry(ToolDefinition definition, ToolInvocationTarget target) {
        this.definition = Objects.requireNonNull(definition);
        this.target = Objects.requireNonNull(target);
    }

    public ToolDefinition definition() {
        return definition;
    }

    public ToolInvocationTarget target() {
        return target;
    }
}
