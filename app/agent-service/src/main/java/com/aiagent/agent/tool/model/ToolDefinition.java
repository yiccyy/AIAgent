package com.aiagent.agent.tool.model;

import java.util.Objects;

/** Harness 使用的统一工具定义。 */
public final class ToolDefinition {

    private final String name;
    private final String description;
    private final String inputSchema;

    public ToolDefinition(String name, String description, String inputSchema) {
        this.name = Objects.requireNonNull(name);
        this.description = description == null ? "" : description;
        this.inputSchema = Objects.requireNonNull(inputSchema);
    }

    public String name() {
        return name;
    }

    public String description() {
        return description;
    }

    public String inputSchema() {
        return inputSchema;
    }
}
