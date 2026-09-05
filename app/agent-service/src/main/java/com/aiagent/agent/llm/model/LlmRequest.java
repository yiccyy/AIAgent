package com.aiagent.agent.llm.model;

import com.aiagent.agent.tool.model.ToolDefinition;

import java.util.List;

/** 一轮模型请求，固定消息和工具定义的领域结构。 */
public final class LlmRequest {

    private final List<LlmMessage> messages;
    private final List<ToolDefinition> tools;
    private final ThinkingMode thinkingMode;

    /** 兼容旧调用方，默认使用快速模式。 */
    public LlmRequest(List<LlmMessage> messages, List<ToolDefinition> tools) {
        this(messages, tools, ThinkingMode.FAST);
    }

    /** 创建带单轮思考模式的模型请求，模式由 Agent 主循环而不是供应商适配器决定。 */
    public LlmRequest(List<LlmMessage> messages, List<ToolDefinition> tools, ThinkingMode thinkingMode) {
        this.messages = List.copyOf(messages);
        this.tools = List.copyOf(tools);
        this.thinkingMode = thinkingMode == null ? ThinkingMode.FAST : thinkingMode;
    }

    public List<LlmMessage> messages() {
        return messages;
    }

    public List<ToolDefinition> tools() {
        return tools;
    }

    /** 返回当前请求的思考模式。 */
    public ThinkingMode thinkingMode() {
        return thinkingMode;
    }
}
