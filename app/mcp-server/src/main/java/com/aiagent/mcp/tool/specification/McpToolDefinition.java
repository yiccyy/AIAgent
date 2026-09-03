package com.aiagent.mcp.tool.specification;

import io.modelcontextprotocol.server.McpStatelessServerFeatures;

/**
 * MCP 工具定义及其发布分组。
 *
 * <p>将发布策略与工具处理器绑定，避免配置中心直接感知 Java 工具类。</p>
 */
public class McpToolDefinition {

    private final String publicationGroup;
    private final McpStatelessServerFeatures.SyncToolSpecification specification;

    public McpToolDefinition(String publicationGroup,
        McpStatelessServerFeatures.SyncToolSpecification specification) {
        if (publicationGroup == null || publicationGroup.isBlank()) {
            throw new IllegalArgumentException("工具发布分组不能为空");
        }
        if (specification == null || specification.tool() == null
            || specification.tool().name() == null || specification.tool().name().isBlank()) {
            throw new IllegalArgumentException("MCP 工具定义不完整");
        }
        this.publicationGroup = publicationGroup;
        this.specification = specification;
    }

    public String getPublicationGroup() {
        return publicationGroup;
    }

    public McpStatelessServerFeatures.SyncToolSpecification getSpecification() {
        return specification;
    }

    public String getToolName() {
        return specification.tool().name();
    }
}
