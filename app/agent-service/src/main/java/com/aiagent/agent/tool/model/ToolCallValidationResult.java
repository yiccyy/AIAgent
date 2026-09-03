package com.aiagent.agent.tool.model;

import org.springframework.ai.chat.messages.AssistantMessage;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.experimental.Accessors;

/**
 * 单个模型工具调用的次数限制校验结果。
 */
@Getter
@Accessors(fluent = true)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public final class ToolCallValidationResult {

    /** 模型返回的原始工具调用，用于回填结果和关联事件。 */
    private final AssistantMessage.ToolCall toolCall;
    /** 调用次数、重复调用等前置规则产生的拒绝原因。 */
    private final ToolErrorType rejectionType;

    /** 创建允许执行的工具调用校验结果，供后续生成可执行计划。 */
    public static ToolCallValidationResult allowed(AssistantMessage.ToolCall toolCall) {
        return new ToolCallValidationResult(toolCall, null);
    }

    /** 创建被拦截的工具调用校验结果，保留模型可理解的标准拒绝原因。 */
    public static ToolCallValidationResult rejected(AssistantMessage.ToolCall toolCall,
        ToolErrorType rejectionType) {
        return new ToolCallValidationResult(toolCall, rejectionType);
    }

    /** 判断当前工具调用是否通过前置校验，可以进入 MCP 执行阶段。 */
    public boolean isAllowed() {
        return rejectionType == null;
    }

}
