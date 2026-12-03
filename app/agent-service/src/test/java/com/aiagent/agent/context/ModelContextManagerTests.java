package com.aiagent.agent.context;

import com.aiagent.agent.config.properties.AppProperties.ConversationProperties;
import com.aiagent.agent.conversation.enums.ConversationMode;
import com.aiagent.agent.conversation.service.ToolSummaryBuilder;
import com.aiagent.agent.conversation.service.ToolSummaryCodec;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;
import com.aiagent.agent.llm.model.ThinkingMode;
import com.aiagent.agent.llm.Llm;
import com.aiagent.agent.llm.model.LlmChunk;
import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolCallLimitTracker;
import com.aiagent.agent.tool.model.ToolResult;
import com.aiagent.agent.tool.service.ToolCallComparisonKeyGenerator;

import java.util.List;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** 验证上下文管理器只生成请求视图，并按照预算规划压缩阶段。 */
class ModelContextManagerTests {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldReturnRequestViewWithoutChangingExecutionMessagesWhenWithinBudget() {
        ConversationProperties properties = new ConversationProperties();
        properties.setMaxContextTokens(2000);
        ContextTokenEstimator estimator = new ContextTokenEstimator();
        AgentExecutionContext context = context(List.of(
            LlmMessage.system("系统约束"), LlmMessage.user("当前问题")));
        ModelContextManager manager = new ModelContextManager(
            new ModelContextBudgetService(estimator, properties, objectMapper),
            new ContextCompressionPlanner(estimator, properties));

        LlmRequest request = manager.prepareRequest(context, List.of(), ThinkingMode.FAST);

        assertThat(request.messages()).containsExactlyElementsOf(context.getMessages());
        assertThat(context.getMessages()).hasSize(2);
    }

    @Test
    void shouldPlanToolResultAgingForOverBudgetRequest() {
        ConversationProperties properties = new ConversationProperties();
        properties.setMaxContextTokens(1000);
        ContextTokenEstimator estimator = new ContextTokenEstimator();
        ContextCompressionPlanner planner = new ContextCompressionPlanner(estimator, properties);
        LlmRequest request = new LlmRequest(List.of(
            LlmMessage.system("系统"),
            LlmMessage.tool(List.of(new ToolResult("call-1", "query_log", "x".repeat(3000))))),
            List.of(), ThinkingMode.FAST);

        ContextCompressionPlan plan = planner.plan(request);

        assertThat(plan.requiresCompression()).isTrue();
        assertThat(plan.stages()).containsExactly(ContextCompressionStage.TOOL_RESULT_AGING,
            ContextCompressionStage.TOOL_INTERACTION_COLLAPSE, ContextCompressionStage.FULL_SUMMARY);
    }

    @Test
    void shouldKeepVerifiedFindingWhenOldToolResultIsCompacted() {
        ConversationProperties properties = new ConversationProperties();
        properties.setMaxContextTokens(1000);
        ContextTokenEstimator estimator = new ContextTokenEstimator();
        ToolSummaryCodec codec = new ToolSummaryCodec(objectMapper);
        Llm toolSummaryLlm = new ToolSummaryLlm();
        AgentExecutionContext context = context(List.of(
            LlmMessage.system("系统约束"), LlmMessage.user("排查数据库连接超时"),
            LlmMessage.tool(List.of(new ToolResult("call-1", "query_log", sourceToolResult())))));
        ModelContextManager manager = new ModelContextManager(
            new ModelContextBudgetService(estimator, properties, objectMapper),
            new ContextCompressionPlanner(estimator, properties), new ToolInteractionCollapseProcessor(),
            new FullContextSummaryProcessor(toolSummaryLlm, estimator),
            new ToolSummaryBuilder(toolSummaryLlm, objectMapper, codec), codec);

        LlmRequest request = manager.prepareRequest(context, List.of(), ThinkingMode.FAST);

        assertThat(request.messages()).anyMatch(message -> message.content().contains("【已经确认了什么】")
            && message.content().contains("HikariPool - Connection is not available"));
        assertThat(request.messages()).flatExtracting(LlmMessage::toolResults)
            .anyMatch(result -> result.content().contains("REFERENCE_ONLY"));
        assertThat(context.getToolSummary()).contains("confirmedFindings", "\"evidenceIds\":[7]");
        assertThat(codec.readToolCallIds(context.getToolSummary(), context.getProblemId())).contains("call-1");
    }

    @Test
    void shouldRemoveSummarizedOldToolInteractionsAsCompleteGroups() {
        ToolInteractionCollapseProcessor processor = new ToolInteractionCollapseProcessor();
        ToolCall firstCall = new ToolCall("call-1", "function", "query_log", "{}");
        ToolCall thirdCall = new ToolCall("call-3", "function", "query_metric", "{}");
        ToolCall recentCall = new ToolCall("call-5", "function", "query_status", "{}");
        List<LlmMessage> messages = List.of(
            LlmMessage.system("系统"), LlmMessage.user("问题"),
            LlmMessage.assistant("第一轮工具调用", List.of(firstCall)),
            LlmMessage.tool(List.of(compactedResult("call-1", "query_log"))),
            LlmMessage.assistant("第二轮普通结论", List.of()),
            LlmMessage.assistant("第三轮工具调用", List.of(thirdCall)),
            LlmMessage.tool(List.of(compactedResult("call-3", "query_metric"))),
            LlmMessage.assistant("第四轮", List.of()),
            LlmMessage.assistant("第五轮最新工具调用", List.of(recentCall)),
            LlmMessage.tool(List.of(compactedResult("call-5", "query_status"))));

        LlmRequest request = new LlmRequest(messages, List.of(), ThinkingMode.FAST);
        LlmRequest collapsed = processor.collapse(request, 2, java.util.Set.of("call-1", "call-3", "call-5"));

        assertThat(collapsed.messages()).extracting(LlmMessage::content)
            .containsExactly("系统", "问题", "第一轮工具调用", "第二轮普通结论", "第三轮工具调用", "第四轮",
                "第五轮最新工具调用", "");
        assertThat(collapsed.messages()).flatExtracting(LlmMessage::toolCalls).containsExactly(recentCall);
        assertThat(collapsed.messages()).flatExtracting(LlmMessage::toolResults)
            .extracting(ToolResult::toolCallId).containsExactly("call-5");
        assertThat(request.messages()).containsExactlyElementsOf(messages);
    }

    @Test
    void shouldKeepOldToolInteractionWhenSummaryOrResultIsIncomplete() {
        ToolInteractionCollapseProcessor processor = new ToolInteractionCollapseProcessor();
        ToolCall firstCall = new ToolCall("call-1", "function", "query_log", "{}");
        ToolCall secondCall = new ToolCall("call-2", "function", "query_metric", "{}");
        ToolCall thirdCall = new ToolCall("call-3", "function", "query_status", "{}");
        ToolCall fourthCall = new ToolCall("call-4", "function", "query_trace", "{}");
        List<LlmMessage> messages = List.of(
            LlmMessage.assistant("摘要未覆盖全部调用", List.of(firstCall, secondCall)),
            LlmMessage.tool(List.of(compactedResult("call-1", "query_log"),
                compactedResult("call-2", "query_metric"))),
            LlmMessage.assistant("未经一级压缩", List.of(thirdCall)),
            LlmMessage.tool(List.of(new ToolResult("call-3", "query_status", "{}"))),
            LlmMessage.assistant("结果未返回", List.of(fourthCall)),
            LlmMessage.assistant("最新轮次", List.of()));
        LlmRequest request = new LlmRequest(messages, List.of(), ThinkingMode.FAST);

        LlmRequest collapsed = processor.collapse(request, 1, java.util.Set.of("call-1", "call-3", "call-4"));

        assertThat(collapsed).isSameAs(request);
    }

    /** 创建已经一级压缩的工具结果，明确二级压缩的前置条件。 */
    private ToolResult compactedResult(String toolCallId, String toolName) {
        return new ToolResult(toolCallId, toolName, "{\"resultMode\":\"REFERENCE_ONLY\"}");
    }

    @Test
    void shouldGenerateSummaryAndKeepRecentRounds() {
        FullContextSummaryProcessor processor = new FullContextSummaryProcessor(
            new StubLlm(), new ContextTokenEstimator());
        List<LlmMessage> messages = List.of(
            LlmMessage.system("系统"), LlmMessage.user("原始问题"),
            LlmMessage.assistant("第一轮", List.of()), LlmMessage.tool(List.of()),
            LlmMessage.assistant("第二轮", List.of()), LlmMessage.tool(List.of()),
            LlmMessage.assistant("第三轮", List.of()), LlmMessage.tool(List.of()));

        LlmRequest summarized = processor.summarize(new LlmRequest(messages, List.of(), ThinkingMode.FAST));

        assertThat(summarized.messages().get(0).role()).isEqualTo(LlmMessage.Role.SYSTEM);
        assertThat(summarized.messages()).anyMatch(message -> message.content().contains("摘要内容"));
        assertThat(summarized.messages()).noneMatch(message -> "原始问题".equals(message.content()));
        assertThat(summarized.messages()).anyMatch(message -> "第三轮".equals(message.content()));
    }

    /** 摘要处理器测试替身，确保测试不依赖真实模型服务。 */
    private static final class StubLlm implements Llm {

        @Override
        public Flux<LlmChunk> stream(String taskId, int modelRequestNumber, LlmRequest request) {
            return Flux.empty();
        }

        @Override
        public Mono<String> generateSummaryReactive(List<LlmMessage> messages) {
            return Mono.just("摘要内容");
        }

        @Override
        public String generateSummary(List<LlmMessage> messages) {
            return "摘要内容";
        }

        @Override
        public void checkConfigured() {
        }
    }

    /** 工具摘要模型替身，返回能够通过 Harness 证据校验的结构化增量。 */
    private static final class ToolSummaryLlm implements Llm {

        @Override
        public Flux<LlmChunk> stream(String taskId, int modelRequestNumber, LlmRequest request) {
            return Flux.empty();
        }

        @Override
        public Mono<String> generateSummaryReactive(List<LlmMessage> messages) {
            return Mono.just(generateSummary(messages));
        }

        @Override
        public String generateSummary(List<LlmMessage> messages) {
            return """
                {"completedChecks":[{"groupKey":"db_pool","text":"已查询数据库连接池日志",
                "toolCallIds":["call-1"],"evidenceIds":[7],"keyQuotes":[],"snapshotKeys":[]}],
                "confirmedFindings":[{"groupKey":"db_pool_timeout","text":"数据库连接池连接超时",
                "toolCallIds":["call-1"],"evidenceIds":[7],
                "keyQuotes":["HikariPool - Connection is not available"],"snapshotKeys":[]}],
                "excludedDirections":[],"pendingItems":[]}
                """;
        }

        @Override
        public void checkConfigured() {
        }
    }

    private String sourceToolResult() {
        return "{\"status\":\"SUCCESS\",\"description\":\"查询完成\",\"result\":{\"message\":\""
            + "HikariPool - Connection is not available\",\"padding\":\"" + "x".repeat(5000)
            + "\"},\"evidenceIds\":[7]}";
    }

    private AgentExecutionContext context(List<LlmMessage> messages) {
        return new AgentExecutionContext("task-context-manager", "conversation-context-manager", 1L, 2L,
            messages, ConversationMode.PROBLEM, "problem-1", "executor-1", 1, System.nanoTime(),
            new ToolCallLimitTracker(new com.aiagent.agent.config.properties.AppProperties.ToolCallProperties(),
                new ToolCallComparisonKeyGenerator(objectMapper)));
    }
}
