package com.aiagent.agent.tool.model;

import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.tool.service.ToolCallComparisonKeyGenerator;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.messages.AssistantMessage;

/**
 * 记录单次 Agent 任务的工具调用次数和重复调用次数。
 */
public class ToolCallLimitTracker {

    /** 当前任务的工具调用上限配置。 */
    private final ToolCallProperties properties;
    /** 生成稳定的工具名和参数组合键。 */
    private final ToolCallComparisonKeyGenerator comparisonKeyGenerator;
    /** 每个工具参数组合已经被模型请求的次数。 */
    private final Map<String, Integer> repeatedCallCounts = new HashMap<>();
    /** 当前任务累计收到的工具调用数量。 */
    private int totalCallCount;

    /** 创建工具调用预算跟踪器，用于限制任务总调用、单轮调用和重复调用。 */
    public ToolCallLimitTracker(ToolCallProperties properties,
        ToolCallComparisonKeyGenerator comparisonKeyGenerator) {
        this.properties = properties;
        this.comparisonKeyGenerator = comparisonKeyGenerator;
    }

    /**
     * 评估模型本轮工具调用是否允许执行，防止失控循环和单轮过量调用。
     *
     * 校验步骤：1、按模型原始顺序计算任务调用次数；2、校验单次模型响应上限；
     * 3、校验重复调用上限。
     */
    public List<ToolCallValidationResult> validate(List<AssistantMessage.ToolCall> toolCalls) {
        List<ToolCallValidationResult> validationResults = new ArrayList<>(toolCalls.size());
        for (int index = 0; index < toolCalls.size(); index++) {
            validationResults.add(validateSingleCall(toolCalls.get(index), index));
        }
        return List.copyOf(validationResults);
    }

    /** 判断任务是否已经耗尽工具调用预算，供 Agent 切换到无工具最终回答。 */
    public boolean isLimitReached() {
        return getRemainingCalls() == 0;
    }

    /** 计算当前任务还可以继续发起的工具调用数量，避免剩余次数出现负数。 */
    public int getRemainingCalls() {
        return Math.max(0, properties.getMaxCallsPerTask() - totalCallCount);
    }

    /**
     * 记录并校验本轮工具调用，统一处理总量限制和重复调用限制。
     *
     * 校验步骤：1、增加任务调用次数；2、校验任务和单次模型响应上限；
     * 3、登记并校验重复调用次数。
     */
    private ToolCallValidationResult validateSingleCall(AssistantMessage.ToolCall toolCall,
        int modelResponseIndex) {
        totalCallCount++;
        if (totalCallCount > properties.getMaxCallsPerTask()) {
            return ToolCallValidationResult.rejected(toolCall, ToolErrorType.CALL_LIMIT_EXCEEDED);
        }
        if (modelResponseIndex >= properties.getMaxCallsPerModelResponse()) {
            return ToolCallValidationResult.rejected(toolCall, ToolErrorType.MODEL_RESPONSE_CALL_LIMIT_EXCEEDED);
        }
        String comparisonKey = comparisonKeyGenerator.generateComparisonKey(toolCall);
        int repeatedCallCount = repeatedCallCounts.merge(comparisonKey, 1, Integer::sum);
        if (repeatedCallCount > properties.getMaxRepeatedCalls()) {
            return ToolCallValidationResult.rejected(toolCall, ToolErrorType.REPEATED_CALL_LIMIT_EXCEEDED);
        }
        return ToolCallValidationResult.allowed(toolCall);
    }
}
