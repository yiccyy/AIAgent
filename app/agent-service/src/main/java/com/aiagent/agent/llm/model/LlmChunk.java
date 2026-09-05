package com.aiagent.agent.llm.model;

import com.aiagent.agent.tool.model.ToolCall;

import java.util.List;

/** 模型流式响应的统一事件，模型适配器在结束事件中提供完整工具调用。 */
public final class LlmChunk {

    private final String text;
    private final List<ToolCall> toolCalls;
    private final boolean completed;

    private LlmChunk(String text, List<ToolCall> toolCalls, boolean completed) {
        this.text = text == null ? "" : text;
        this.toolCalls = List.copyOf(toolCalls == null ? List.of() : toolCalls);
        this.completed = completed;
    }

    /** 创建文本增量事件。 */
    public static LlmChunk text(String text) {
        return new LlmChunk(text, List.of(), false);
    }

    /** 创建携带完整工具调用的模型结束事件。 */
    public static LlmChunk completed(List<ToolCall> toolCalls) {
        return new LlmChunk("", toolCalls, true);
    }

    public String text() {
        return text;
    }

    public List<ToolCall> toolCalls() {
        return toolCalls;
    }

    public boolean completed() {
        return completed;
    }
}
