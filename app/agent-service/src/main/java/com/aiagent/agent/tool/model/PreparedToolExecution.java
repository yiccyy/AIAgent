package com.aiagent.agent.tool.model;

import java.util.Objects;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.experimental.Accessors;
import com.aiagent.agent.tool.api.ToolInvocationTarget;

/**
 * 在任何并发提交前完成校验并冻结的单次工具执行计划。
 */
@Getter
@Accessors(fluent = true)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public final class PreparedToolExecution {

    /** 模型本轮返回的原始工具调用，包含稳定的 toolCallId。 */
    private final ToolCall toolCall;
    /** 已从当前工具目录解析出的可执行目标。 */
    private final ToolInvocationTarget invocationTarget;
    /** 经 JSON 解析且通过 Schema 校验的原始参数文本。 */
    private final String argumentsJson;
    /** 工具定义哈希，用于防止客户端与服务端定义不一致。 */
    private final String schemaHash;
    /** 前置校验拒绝原因；为空表示允许进入工具执行阶段。 */
    private final ToolErrorType rejectionType;

    /** 1、保存已解析工具、规范参数和定义哈希；2、构造允许进入线程池的计划。 */
    public static PreparedToolExecution executable(ToolCall toolCall,
        ToolInvocationTarget invocationTarget, String argumentsJson, String schemaHash) {
        return new PreparedToolExecution(Objects.requireNonNull(toolCall), Objects.requireNonNull(invocationTarget),
            Objects.requireNonNull(argumentsJson), Objects.requireNonNull(schemaHash), null);
    }

    /**
     * 创建内部工具计划。内部工具由内部执行器按工具名分派，不经过通用目标回调；
     * 仍保留一个占位目标，是为了让生命周期和并发计划统一判断为可执行。
     */
    public static PreparedToolExecution internal(ToolCall toolCall, String argumentsJson) {
        ToolInvocationTarget internalTarget = (arguments, context) -> {
            throw new UnsupportedOperationException("内部工具必须由内部执行器分派");
        };
        return executable(toolCall, internalTarget, normalizeArguments(argumentsJson), "internal");
    }

    /** 1、保存模型调用和标准拒绝原因；2、保证该计划不会调用外部工具。 */
    public static PreparedToolExecution rejected(ToolCall toolCall,
        ToolErrorType rejectionType) {
        return new PreparedToolExecution(Objects.requireNonNull(toolCall), null,
            normalizeArguments(toolCall.arguments()), null, Objects.requireNonNull(rejectionType));
    }

    /** 1、检查是否具有执行回调；2、检查是否没有拒绝原因。 */
    public boolean isExecutable() {
        return invocationTarget != null && rejectionType == null;
    }

    /** 1、把空参数统一为 JSON 对象；2、保留非空参数供审计和错误回填。 */
    private static String normalizeArguments(String arguments) {
        return arguments == null || arguments.isBlank() ? "{}" : arguments;
    }
}
