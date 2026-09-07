package com.aiagent.agent.context;

import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolDefinition;
import com.aiagent.agent.tool.model.ToolResult;

import org.springframework.stereotype.Component;

/**
 * 在模型调用前保守估算上下文 Token 数量。
 */
@Component
public class ContextTokenEstimator {

    /**
     * 估算步骤：1. 统计 Unicode 码点；2. 中英文混合按每两个码点一个 Token 保守估算；
     * 3. 增加消息结构开销。
     */
    public int estimateTokens(String content) {
        if (content == null || content.isEmpty()) {
            return 8;
        }
        int codePoints = content.codePointCount(0, content.length());
        return (int) Math.ceil(codePoints / 2.0D) + 8;
    }

    /**
     * 估算一整次模型输入的 Token 数量。
     *
     * <p>执行步骤：1、统计消息正文和角色结构；2、统计工具调用及工具结果；
     * 3、统计工具描述和 JSON Schema；4、汇总固定请求开销。
     * 这里故意把结构字段也纳入估算，因为模型实际请求不只有消息正文。</p>
     */
    public int estimateRequestTokens(LlmRequest request) {
        if (request == null) {
            return 0;
        }
        int tokens = 16;
        tokens += request.messages().stream().mapToInt(this::estimateMessageTokens).sum();
        tokens += request.tools().stream().mapToInt(this::estimateToolDefinitionTokens).sum();
        return tokens;
    }

    /** 估算单条消息的正文、角色以及工具关联字段。 */
    private int estimateMessageTokens(LlmMessage message) {
        int tokens = estimateTokens(message.role().name()) + estimateTokens(message.content());
        tokens += message.toolCalls().stream().mapToInt(this::estimateToolCallTokens).sum();
        tokens += message.toolResults().stream().mapToInt(this::estimateToolResultTokens).sum();
        return tokens;
    }

    /** 估算模型工具调用中的标识、类型、名称和参数。 */
    private int estimateToolCallTokens(ToolCall toolCall) {
        return estimateTokens(toolCall.id()) + estimateTokens(toolCall.type())
            + estimateTokens(toolCall.name()) + estimateTokens(toolCall.arguments());
    }

    /** 估算工具结果中的调用标识、工具名称和模型可见内容。 */
    private int estimateToolResultTokens(ToolResult toolResult) {
        return estimateTokens(toolResult.toolCallId()) + estimateTokens(toolResult.toolName())
            + estimateTokens(toolResult.content());
    }

    /** 估算工具名称、说明和输入 Schema，避免忽略工具定义占用的上下文。 */
    private int estimateToolDefinitionTokens(ToolDefinition toolDefinition) {
        return estimateTokens(toolDefinition.name()) + estimateTokens(toolDefinition.description())
            + estimateTokens(toolDefinition.inputSchema());
    }
}
