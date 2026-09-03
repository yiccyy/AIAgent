package com.aiagent.agent.tool.mcp.model;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.Getter;
import org.springframework.ai.tool.ToolCallback;

/** MCP 工具注册表的一致性快照，任务执行期间只读并保持工具定义不变。 */
@Getter
public final class McpToolRegistrySnapshot {

    /** 供模型使用的不可变工具列表。 */
    private final List<ToolCallback> tools;
    /** 供 Agent 前置校验使用的工具名称索引。 */
    private final Map<String, ToolCallback> toolsByName;
    /** 本快照完成 MCP 工具列表读取并通过完整校验的时间。 */
    private final Instant refreshedAt;

    /** 创建步骤：1、复制不可变工具列表；2、建立名称索引；3、记录成功刷新时间。 */
    public McpToolRegistrySnapshot(List<ToolCallback> tools, Instant refreshedAt) {
        this.tools = List.copyOf(tools);
        this.toolsByName = buildToolIndex(this.tools);
        this.refreshedAt = refreshedAt;
    }

    /** 判断步骤：1、计算快照年龄；2、超过最大容忍时间则标记为不可用。 */
    public boolean isOlderThan(Instant now, Duration maxStaleTime) {
        return refreshedAt.plus(maxStaleTime).isBefore(now);
    }

    /** 建立步骤：1、按工具名写入索引；2、发现重名时拒绝整个快照。 */
    private Map<String, ToolCallback> buildToolIndex(List<ToolCallback> callbacks) {
        Map<String, ToolCallback> index = new LinkedHashMap<>();
        callbacks.forEach(callback -> {
            String toolName = callback.getToolDefinition().name();
            if (index.putIfAbsent(toolName, callback) != null) {
                throw new IllegalArgumentException("MCP 返回了重复的工具名称: " + toolName);
            }
        });
        return Map.copyOf(index);
    }
}
