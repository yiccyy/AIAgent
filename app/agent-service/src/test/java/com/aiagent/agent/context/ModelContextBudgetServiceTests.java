package com.aiagent.agent.context;

import com.aiagent.agent.config.properties.AppProperties.ConversationProperties;
import com.aiagent.agent.conversation.enums.ConversationMode;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;
import com.aiagent.agent.llm.model.ThinkingMode;
import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.tool.model.ToolCallLimitTracker;
import com.aiagent.agent.tool.model.ToolResult;
import com.aiagent.agent.tool.service.ToolCallComparisonKeyGenerator;

import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 验证模型调用前的上下文总预算和旧工具结果渐进缩减。 */
class ModelContextBudgetServiceTests {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldCompactOldToolResultBeforeLatestResult() {
        // 1、构造超预算的旧工具结果；2、保留最新工具结果；
        // 3、验证旧结果只保留元信息。
        ConversationProperties properties = new ConversationProperties();
        properties.setMaxContextTokens(1000);
        AgentExecutionContext context = context(List.of(
            LlmMessage.system("系统约束"),
            LlmMessage.user("当前问题"),
            LlmMessage.tool(List.of(new ToolResult("old-call", "old-tool",
                "{\"status\":\"SUCCESS\",\"evidenceIds\":[7],\"result\":{\"content\":\""
                    + "x".repeat(3000) + "\"}}", "snapshot-old"))),
            LlmMessage.tool(List.of(new ToolResult("new-call", "new-tool", "最新结果")))
        ));
        ModelContextBudgetService service = new ModelContextBudgetService(new ContextTokenEstimator(), properties,
            objectMapper);

        LlmRequest request = service.prepareRequest(context, List.of(), ThinkingMode.FAST);

        assertThat(request.messages().get(2).toolResults().get(0).content())
            .contains("REFERENCE_ONLY", "OLD_TOOL_RESULT_COMPACTED", "evidenceIds",
                "snapshot-old", "readToolResultSnapshot");
        assertThat(request.messages().get(3).toolResults().get(0).content()).isEqualTo("最新结果");
        assertThat(request.messages().get(2).toolResults().get(0).toolCallId()).isEqualTo("old-call");
        assertThat(context.getMessages().get(2).toolResults().get(0).content()).contains("x".repeat(3000));
    }

    @Test
    void shouldRejectRequestWhenNonToolMessagesAlreadyExceedBudget() {
        // 1、构造无法通过工具结果缩减解决的历史消息；2、确认模型调用被安全拒绝。
        ConversationProperties properties = new ConversationProperties();
        properties.setMaxContextTokens(1000);
        AgentExecutionContext context = context(List.of(
            LlmMessage.system("x".repeat(3000)), LlmMessage.user("当前问题")));
        ModelContextBudgetService service = new ModelContextBudgetService(new ContextTokenEstimator(), properties,
            objectMapper);

        assertThatThrownBy(() -> service.prepareRequest(context, List.of(), ThinkingMode.FAST))
            .hasMessageContaining("模型上下文超过配置上限");
    }

    private AgentExecutionContext context(List<LlmMessage> messages) {
        return new AgentExecutionContext("task-context", "conversation-context", 1L, 2L, messages,
            ConversationMode.PROBLEM, "problem-1", "executor-1", 1, System.nanoTime(),
            new ToolCallLimitTracker(new com.aiagent.agent.config.properties.AppProperties.ToolCallProperties(),
                new ToolCallComparisonKeyGenerator(objectMapper)));
    }
}
