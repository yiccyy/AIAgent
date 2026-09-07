package com.aiagent.agent.context;

import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolDefinition;
import com.aiagent.agent.tool.model.ToolResult;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 验证完整模型请求的 Token 估算会覆盖消息、工具调用、工具结果和工具定义。 */
class ContextTokenEstimatorTests {

    private final ContextTokenEstimator estimator = new ContextTokenEstimator();

    @Test
    void shouldIncludeToolFieldsWhenEstimatingRequestTokens() {
        // 1、准备只有用户消息的请求；2、增加工具调用和工具定义；
        // 3、确认估算值随实际输入增长。
        LlmRequest userRequest = new LlmRequest(List.of(LlmMessage.user("检查服务")), List.of());
        LlmRequest toolRequest = new LlmRequest(List.of(
            LlmMessage.user("检查服务"),
            LlmMessage.assistant("", List.of(new ToolCall("call-1", "function", "query_status",
                "{\"appId\":\"demo\"}"))),
            LlmMessage.tool(List.of(new ToolResult("call-1", "query_status", "{\"status\":\"UP\"}")))
        ), List.of(new ToolDefinition("query_status", "查询服务状态", "{\"type\":\"object\"}")));

        assertThat(estimator.estimateRequestTokens(toolRequest))
            .isGreaterThan(estimator.estimateRequestTokens(userRequest));
    }
}
