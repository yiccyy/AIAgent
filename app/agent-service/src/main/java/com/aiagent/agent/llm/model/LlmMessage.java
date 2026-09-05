package com.aiagent.agent.llm.model;

import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolResult;

import java.util.List;
import java.util.Objects;

/** 模型上下文中的统一消息，不携带任何模型框架类型。 */
public final class LlmMessage {

    public enum Role {
        SYSTEM,
        USER,
        ASSISTANT,
        TOOL
    }

    private final Role role;
    private final String content;
    private final List<ToolCall> toolCalls;
    private final List<ToolResult> toolResults;

    private LlmMessage(Role role, String content, List<ToolCall> toolCalls,
        List<ToolResult> toolResults) {
        this.role = Objects.requireNonNull(role);
        this.content = content == null ? "" : content;
        this.toolCalls = List.copyOf(toolCalls == null ? List.of() : toolCalls);
        this.toolResults = List.copyOf(toolResults == null ? List.of() : toolResults);
    }

    /** 创建系统约束消息。 */
    public static LlmMessage system(String content) {
        return new LlmMessage(Role.SYSTEM, content, List.of(), List.of());
    }

    /** 创建用户消息。 */
    public static LlmMessage user(String content) {
        return new LlmMessage(Role.USER, content, List.of(), List.of());
    }

    /** 创建普通助手消息。 */
    public static LlmMessage assistant(String content, List<ToolCall> toolCalls) {
        return new LlmMessage(Role.ASSISTANT, content, toolCalls, List.of());
    }

    /** 创建工具结果消息，供下一轮模型请求使用。 */
    public static LlmMessage tool(List<ToolResult> toolResults) {
        return new LlmMessage(Role.TOOL, "", List.of(), toolResults);
    }

    public Role role() {
        return role;
    }

    public String content() {
        return content;
    }

    public List<ToolCall> toolCalls() {
        return toolCalls;
    }

    public List<ToolResult> toolResults() {
        return toolResults;
    }
}
