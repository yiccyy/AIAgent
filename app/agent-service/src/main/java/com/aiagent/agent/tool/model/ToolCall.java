package com.aiagent.agent.tool.model;

import java.util.Objects;

/** Harness 使用的统一工具调用结构，不依赖任何模型框架。 */
public final class ToolCall {

    private final String id;
    private final String type;
    private final String name;
    private final String arguments;

    public ToolCall(String id, String type, String name, String arguments) {
        this.id = id;
        this.type = type == null || type.isBlank() ? "function" : type;
        this.name = Objects.requireNonNull(name);
        this.arguments = arguments == null || arguments.isBlank() ? "{}" : arguments;
    }

    public String id() {
        return id;
    }

    public String type() {
        return type;
    }

    public String name() {
        return name;
    }

    public String arguments() {
        return arguments;
    }
}
