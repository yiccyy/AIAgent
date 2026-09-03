package com.aiagent.mcp.tool.specification;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** MCP 工具定义集合，负责校验工具名唯一并提供稳定查询。 */
public class McpToolDefinitions {

    private final List<McpToolDefinition> definitions;
    private final Map<String, McpToolDefinition> definitionsByName;

    public McpToolDefinitions(List<McpToolDefinition> definitions) {
        if (definitions == null || definitions.isEmpty()) {
            throw new IllegalArgumentException("MCP 工具定义不能为空");
        }
        this.definitions = List.copyOf(definitions);
        this.definitionsByName = this.definitions.stream().collect(Collectors.toUnmodifiableMap(
            McpToolDefinition::getToolName, Function.identity(), (left, right) -> {
                throw new IllegalArgumentException("MCP 工具名称重复: " + left.getToolName());
            }));
    }

    public List<McpToolDefinition> getDefinitions() {
        return definitions;
    }

    public McpToolDefinition getRequired(String toolName) {
        McpToolDefinition definition = definitionsByName.get(toolName);
        if (definition == null) {
            throw new IllegalArgumentException("MCP 工具不存在: " + toolName);
        }
        return definition;
    }
}
