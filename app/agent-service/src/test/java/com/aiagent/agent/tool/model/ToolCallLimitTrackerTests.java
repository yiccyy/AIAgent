package com.aiagent.agent.tool.model;

import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.tool.service.ToolCallComparisonKeyGenerator;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import tools.jackson.databind.ObjectMapper;

/**
 * 验证单任务、单次模型响应和相同调用的次数限制规则。
 */
class ToolCallLimitTrackerTests {

    private ToolCallProperties properties;
    private ToolCallComparisonKeyGenerator comparisonKeyGenerator;

    @BeforeEach
    void setUp() {
        // 1、创建默认工具配置；2、创建支持 JSON 规范化的调用比较键生成器。
        properties = new ToolCallProperties();
        comparisonKeyGenerator = new ToolCallComparisonKeyGenerator(new ObjectMapper());
    }

    @Test
    void shouldCountModelResponseRejectedCallsTowardTaskLimit() {
        // 1、将单次响应上限设为二；2、一次请求四次；
        // 3、验证后两次被拒绝但仍计入任务总次数。
        properties.setMaxCallsPerTask(6);
        properties.setMaxCallsPerModelResponse(2);
        ToolCallLimitTracker limitTracker = new ToolCallLimitTracker(properties, comparisonKeyGenerator);

        List<ToolCallValidationResult> validationResults = limitTracker.validate(List.of(
            toolCall("call-1", "{\"page\":1}"),
            toolCall("call-2", "{\"page\":2}"),
            toolCall("call-3", "{\"page\":3}"),
            toolCall("call-4", "{\"page\":4}")));

        assertThat(validationResults).extracting(ToolCallValidationResult::isAllowed)
            .containsExactly(true, true, false, false);
        assertThat(validationResults.get(2).rejectionType())
            .isEqualTo(ToolErrorType.MODEL_RESPONSE_CALL_LIMIT_EXCEEDED);
        assertThat(limitTracker.getRemainingCalls()).isEqualTo(2);
    }

    @Test
    void shouldRejectCallsAfterTaskLimitIsReached() {
        // 1、将任务总次数设为二；2、一次请求三次；3、验证第三次被任务次数限制拒绝。
        properties.setMaxCallsPerTask(2);
        properties.setMaxCallsPerModelResponse(2);
        properties.setMaxRepeatedCalls(2);
        ToolCallLimitTracker limitTracker = new ToolCallLimitTracker(properties, comparisonKeyGenerator);

        List<ToolCallValidationResult> validationResults = limitTracker.validate(List.of(
            toolCall("call-1", "{\"page\":1}"),
            toolCall("call-2", "{\"page\":2}"),
            toolCall("call-3", "{\"page\":3}")));

        assertThat(validationResults.get(2).rejectionType()).isEqualTo(ToolErrorType.CALL_LIMIT_EXCEEDED);
        assertThat(limitTracker.isLimitReached()).isTrue();
    }

    @Test
    void shouldTreatDifferentJsonKeyOrderAsIdenticalCall() {
        // 1. 使用不同键顺序请求相同查询；2. 连续判定三轮；
        // 3. 验证第三次被相同调用限制拒绝。
        ToolCallLimitTracker limitTracker = new ToolCallLimitTracker(properties, comparisonKeyGenerator);

        ToolCallValidationResult first = limitTracker.validate(List.of(
            toolCall("call-1", "{\"name\":\"order\",\"page\":1}"))).get(0);
        ToolCallValidationResult second = limitTracker.validate(List.of(
            toolCall("call-2", "{\"page\":1,\"name\":\"order\"}"))).get(0);
        ToolCallValidationResult third = limitTracker.validate(List.of(
            toolCall("call-3", "{\"name\":\"order\",\"page\":1}"))).get(0);

        assertThat(first.isAllowed()).isTrue();
        assertThat(second.isAllowed()).isTrue();
        assertThat(third.rejectionType()).isEqualTo(ToolErrorType.REPEATED_CALL_LIMIT_EXCEEDED);
    }

    /**
     * 构造步骤：1. 接收调用标识和参数；2. 创建固定工具名的查询调用。
     */
    private AssistantMessage.ToolCall toolCall(String callId, String arguments) {
        return new AssistantMessage.ToolCall(callId, "function", "service_status", arguments);
    }
}
