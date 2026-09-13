package com.aiagent.agent.tool.mcp.model;

import com.aiagent.agent.tool.api.ToolInvocationTarget;
import com.aiagent.agent.tool.model.ToolDefinition;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.Getter;

/** MCP 工具注册表的一致性快照，任务执行期间只读并保持工具定义不变。 */
@Getter
public final class McpToolRegistrySnapshot {

    /** 供模型使用的不可变工具列表。 */
    private final List<ToolDefinition> tools;
    /** 供 Agent 前置校验使用的工具名称索引。 */
    private final Map<String, McpToolEntry> toolsByName;
    /** 本快照完成 MCP 工具列表读取并通过完整校验的时间。 */
    private final Instant refreshedAt;

    /** 创建步骤：1、按名称固定工具顺序；2、复制不可变工具列表；3、建立名称索引。 */
    public McpToolRegistrySnapshot(List<McpToolEntry> entries, Instant refreshedAt) {
        List<McpToolEntry> orderedEntries = entries.stream()
            .sorted(Comparator.comparing(entry -> entry.definition().name()))
            .toList();
        // MCP 服务返回顺序可能变化；固定顺序才能让工具定义形成稳定的模型输入前缀。
        this.tools = orderedEntries.stream().map(McpToolEntry::definition).toList();
        this.toolsByName = buildToolIndex(orderedEntries);
        this.refreshedAt = refreshedAt;
    }

    /** 判断步骤：1、计算快照年龄；2、超过最大容忍时间则标记为不可用。 */
    public boolean isOlderThan(Instant now, Duration maxStaleTime) {
        return refreshedAt.plus(maxStaleTime).isBefore(now);
    }

    /** 建立步骤：1、按工具名写入索引；2、发现重名时拒绝整个快照。 */
    private Map<String, McpToolEntry> buildToolIndex(List<McpToolEntry> entries) {
        Map<String, McpToolEntry> index = new LinkedHashMap<>();
        entries.forEach(entry -> {
            String toolName = entry.definition().name();
            if (index.putIfAbsent(toolName, entry) != null) {
                throw new IllegalArgumentException("MCP 返回了重复的工具名称: " + toolName);
            }
        });
        return Map.copyOf(index);
    }

    /** 根据工具名读取本快照中的不可变执行目标。 */
    public ToolInvocationTarget target(String toolName) {
        McpToolEntry entry = toolsByName.get(toolName);
        return entry == null ? null : entry.target();
    }

    /** 根据工具名读取本快照中的工具定义。 */
    public ToolDefinition definition(String toolName) {
        McpToolEntry entry = toolsByName.get(toolName);
        return entry == null ? null : entry.definition();
    }
}
