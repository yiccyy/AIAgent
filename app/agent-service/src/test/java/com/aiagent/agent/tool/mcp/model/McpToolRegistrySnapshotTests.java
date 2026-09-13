package com.aiagent.agent.tool.mcp.model;

import com.aiagent.agent.tool.model.ToolDefinition;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** 验证 MCP 工具快照对模型暴露稳定的工具顺序。 */
class McpToolRegistrySnapshotTests {

    @Test
    void shouldSortToolsByNameForStablePromptPrefix() {
        McpToolRegistrySnapshot snapshot = new McpToolRegistrySnapshot(List.of(
            entry("z-last"), entry("a-first"), entry("m-middle")), Instant.now());

        assertThat(snapshot.getTools()).extracting(ToolDefinition::name)
            .containsExactly("a-first", "m-middle", "z-last");
    }

    private McpToolEntry entry(String name) {
        return new McpToolEntry(new ToolDefinition(name, "工具", "{\"type\":\"object\"}"),
            (arguments, context) -> "{}");
    }
}
