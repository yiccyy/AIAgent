package com.aiagent.agent.context;

import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.properties.AppProperties.ConversationProperties;
import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.conversation.cache.ProblemContextData;
import com.aiagent.agent.conversation.entity.ConversationEventEntity;
import com.aiagent.agent.conversation.entity.ConversationMessageEntity;
import com.aiagent.agent.conversation.entity.ProblemContextEntity;
import com.aiagent.agent.conversation.enums.ConversationMode;
import com.aiagent.agent.conversation.service.ConversationCacheService;
import com.aiagent.agent.conversation.service.ConversationQueryService;
import com.aiagent.agent.conversation.service.ConversationSummaryService;
import com.aiagent.agent.conversation.service.ToolSummaryBuilder;
import com.aiagent.agent.conversation.service.ToolSummaryCodec;
import com.aiagent.agent.llm.Llm;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;
import com.aiagent.agent.llm.model.ModelCallScope;
import com.aiagent.agent.llm.model.ThinkingMode;
import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.model.TaskStartResult;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolCallLimitTracker;
import com.aiagent.agent.tool.model.ToolResult;
import com.aiagent.agent.tool.service.ToolCallComparisonKeyGenerator;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

/** 验证压缩内容跨任务复用、事件完整还原以及再次压缩不丢历史。 */
class ProblemContextTests {
    private final ObjectMapper json = new ObjectMapper();
    private final ProblemContextCodec codec = new ProblemContextCodec(json);

    @Test
    void shouldRoundTripHistoryWithoutRuntimeMessagesOrDuplicateSummaries() {
        // 保存后恢复：摘要、正文、工具参数和隐藏快照保留，旧时间和任务限制不保留。
        List<LlmMessage> source = List.of(LlmMessage.system("系统提示"),
            LlmMessage.system(ProblemContextCodec.SUMMARY_PREFIX + "已确认信息"),
            LlmMessage.system(ToolSummaryCodec.CONTEXT_PREFIX + "检查进度"), LlmMessage.user("原始问题"),
            LlmMessage.assistant("检查说明", List.of(new ToolCall("a", "function", "query", "{}"))),
            LlmMessage.tool(List.of(new ToolResult("a", "query", "UNKNOWN", "snapshot-1"))),
            LlmMessage.system("当前系统时间：旧时间"), LlmMessage.system("本任务次数已耗尽"));
        List<LlmMessage> restored = codec.decode(codec.encode(source));
        assertThat(restored).extracting(LlmMessage::content)
            .containsExactly(ProblemContextCodec.SUMMARY_PREFIX + "已确认信息",
                ToolSummaryCodec.CONTEXT_PREFIX + "检查进度", "原始问题", "检查说明", "");
        assertThat(restored.get(4).toolResults().get(0).snapshotKey()).isEqualTo("snapshot-1");
        assertThat(restored.get(4).toolResults().get(0).content()).isEqualTo("UNKNOWN");
    }

    @Test
    void shouldRestoreOneModelRoundWithOutOfOrderToolResults() {
        List<ConversationEventEntity> events = List.of(event("USER_MESSAGE", 1, "问题", null),
            event("ASSISTANT_MESSAGE", 2, "同时检查", null), event("TOOL_CALL", 3, "", "a"),
            event("TOOL_CALL", 4, "", "b"), event("TOOL_RESULT", 5, "FAILED", "b"),
            event("TOOL_RESULT", 6, "UNKNOWN", "a"));
        List<LlmMessage> messages = new ProblemHistoryBuilder().build(events);
        codec.validate(messages);
        assertThat(messages).hasSize(4);
        assertThat(messages.get(1).toolCalls()).extracting(ToolCall::id).containsExactly("a", "b");
        assertThat(messages.get(1).content()).isEqualTo("同时检查");
        assertThat(messages.get(2).toolResults().get(0).content()).isEqualTo("FAILED");
        assertThat(messages.get(3).toolResults().get(0).toolCallId()).isEqualTo("a");
    }

    @Test
    void shouldRejectIncompleteToolHistory() {
        assertThatThrownBy(() -> codec.encode(List.of(LlmMessage.assistant("",
            List.of(new ToolCall("a", "function", "query", "{}"))), LlmMessage.user("新问题"))))
            .hasMessageContaining("缺少结果");
        assertThatThrownBy(() -> codec.decode("{}" )).hasMessageContaining("格式");
    }

    @Test
    void shouldRestoreSavedHistoryAndAppendCurrentInputOnlyOnce() {
        ConversationCacheService oldCache = mock(ConversationCacheService.class);
        ConversationQueryService oldQuery = mock(ConversationQueryService.class);
        ConversationSummaryService oldSummary = mock(ConversationSummaryService.class);
        ProblemContextService service = mock(ProblemContextService.class);
        AgentExecutionContextBuilder builder = new AgentExecutionContextBuilder(oldCache, oldQuery, oldSummary,
            new ConversationProperties(), new ToolCallProperties(), new ToolCallComparisonKeyGenerator(json),
            new ContextTokenEstimator(), new ToolSummaryCodec(json), Clock.systemUTC());
        builder.setProblemContextService(service);
        AgentTaskEntity task = task();
        ConversationMessageEntity input = new ConversationMessageEntity();
        input.setContent("当前问题");
        ProblemContextEntity saved = new ProblemContextEntity();
        saved.setVersion(3);
        saved.setToolSummary("结构化工具摘要");
        ProblemContextData data = new ProblemContextData(saved, List.of(), 12);
        UserRequestContext user = new UserRequestContext("tenant", "user");
        when(service.load(user, task)).thenReturn(data);
        when(service.messages(data)).thenReturn(List.of(
            LlmMessage.system(ProblemContextCodec.SUMMARY_PREFIX + "旧摘要"), LlmMessage.user("当前问题")));
        AgentExecutionContext context = builder.buildContext(user,
            new TaskStartResult(task, ConversationMode.PROBLEM, null, input, null, false));
        assertThat(context.getMessages()).extracting(LlmMessage::content).filteredOn("当前问题"::equals).hasSize(1);
        assertThat(context.getMessages().get(0).content()).isEqualTo("新系统提示");
        assertThat(context.getHistoryVersion()).isEqualTo(3);
        assertThat(context.getHistoryEventSequence()).isEqualTo(12);
        assertThat(context.getToolSummary()).isEqualTo("结构化工具摘要");
        verifyNoInteractions(oldCache, oldQuery, oldSummary);
    }

    @Test
    void shouldSaveCompressionOnceAndReuseItInNextModelRound() {
        ConversationProperties properties = new ConversationProperties();
        properties.setMaxContextTokens(1000);
        Llm llm = mock(Llm.class);
        when(llm.generateSummary(anyList(), any(ModelCallScope.class))).thenReturn("压缩后的对话");
        ToolSummaryCodec toolCodec = new ToolSummaryCodec(json);
        ContextTokenEstimator estimator = new ContextTokenEstimator();
        ModelContextManager manager = new ModelContextManager(
            new ModelContextBudgetService(estimator, properties, json),
            new ContextCompressionPlanner(estimator, properties), new ToolInteractionCollapseProcessor(),
            new FullContextSummaryProcessor(llm, estimator), new ToolSummaryBuilder(llm, json, toolCodec), toolCodec);
        ProblemContextService store = mock(ProblemContextService.class);
        manager.setProblemContextService(store);
        AgentExecutionContext context = context(List.of(LlmMessage.system("系统"), LlmMessage.user("旧".repeat(5000)),
            LlmMessage.assistant("旧回答", List.of()), LlmMessage.assistant("最近一轮", List.of()),
            LlmMessage.assistant("最近二轮", List.of()), LlmMessage.user("继续")));
        context.initializeHistory(new UserRequestContext("tenant", "user"), 0, 8);
        manager.prepareRequest(context, List.of(), ThinkingMode.FAST);
        context.addModelMessage(LlmMessage.assistant("最新回答", List.of()));
        manager.prepareRequest(context, List.of(), ThinkingMode.FAST);
        verify(store, times(1)).save(eq(context), anyList());
        ArgumentCaptor<ModelCallScope> scope = ArgumentCaptor.forClass(ModelCallScope.class);
        verify(llm, times(1)).generateSummary(anyList(), scope.capture());
        assertThat(scope.getValue().getTaskId()).isEqualTo("task");
        assertThat(scope.getValue().getPurpose()).isEqualTo("CONTEXT_SUMMARY");
        assertThat(context.getCanonicalMessages()).noneMatch(message -> message.content().contains("旧旧旧"));
    }

    @Test
    void shouldMergePreviousSummaryAndReadEveryPartOfLongHistory() {
        Llm llm = mock(Llm.class);
        when(llm.generateSummary(anyList())).thenReturn("合并后的摘要");
        FullContextSummaryProcessor processor = new FullContextSummaryProcessor(llm, new ContextTokenEstimator());
        String original = "开头" + "中".repeat(50000) + "结尾";
        LlmRequest result = processor.summarize(new LlmRequest(List.of(LlmMessage.system("系统"),
            LlmMessage.system(ProblemContextCodec.SUMMARY_PREFIX + "必须保留的旧约束"), LlmMessage.user(original),
            LlmMessage.assistant("旧回答", List.of()), LlmMessage.assistant("最近1", List.of()),
            LlmMessage.assistant("最近2", List.of())), List.of(), ThinkingMode.FAST));
        ArgumentCaptor<List<LlmMessage>> inputs = ArgumentCaptor.forClass(List.class);
        verify(llm, atLeast(3)).generateSummary(inputs.capture());
        StringBuilder consumed = new StringBuilder();
        for (List<LlmMessage> batch : inputs.getAllValues()) {
            String body = batch.get(1).content();
            assertThat(new ContextTokenEstimator().estimateTokens(body)).isLessThan(12000);
            consumed.append(body.substring(body.indexOf("本批新增正文：\n") + "本批新增正文：\n".length()));
        }
        assertThat(consumed.toString()).contains(original);
        assertThat(inputs.getAllValues().get(0).get(1).content()).contains("必须保留的旧约束");
        assertThat(result.messages()).filteredOn(message -> message.content()
            .startsWith(ProblemContextCodec.SUMMARY_PREFIX)).hasSize(1);
    }

    @Test
    void shouldKeepUserTextEvenWhenItStartsWithSummaryLabel() {
        ConversationProperties properties = new ConversationProperties();
        properties.setMaxContextTokens(1000);
        ToolSummaryCodec toolCodec = new ToolSummaryCodec(json);
        ContextTokenEstimator estimator = new ContextTokenEstimator();
        Llm llm = mock(Llm.class);
        when(llm.generateSummary(anyList(), any(ModelCallScope.class))).thenReturn("{}");
        String userText = ToolSummaryCodec.CONTEXT_PREFIX + "这是用户输入，不是旧摘要";
        List<LlmMessage> messages = List.of(LlmMessage.user(userText),
            LlmMessage.assistant("", List.of(new ToolCall("a", "function", "query", "{}"))),
            LlmMessage.tool(List.of(new ToolResult("a", "query", "x".repeat(5000)))));
        ModelContextManager manager = new ModelContextManager(
            new ModelContextBudgetService(estimator, properties, json),
            new ContextCompressionPlanner(estimator, properties), new ToolInteractionCollapseProcessor(),
            new FullContextSummaryProcessor(llm, estimator), new ToolSummaryBuilder(llm, json, toolCodec), toolCodec);
        LlmRequest result = manager.prepareRequest(context(messages), List.of(), ThinkingMode.FAST);
        assertThat(result.messages()).extracting(LlmMessage::content).contains(userText);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3})
    void shouldReuseEveryCompressionStageAfterSerialization(int stage) {
        ConversationProperties properties = new ConversationProperties();
        properties.setMaxContextTokens(2000);
        ContextTokenEstimator estimator = new ContextTokenEstimator();
        Llm llm = mock(Llm.class);
        when(llm.generateSummary(anyList())).thenReturn("会话摘要");
        List<LlmMessage> messages = new ArrayList<>(List.of(LlmMessage.system("旧系统"), LlmMessage.user("旧问题"),
            LlmMessage.assistant("检查说明", List.of(new ToolCall("a", "function", "query", "{}"))),
            LlmMessage.tool(List.of(new ToolResult("a", "query", "{\"status\":\"SUCCESS\",\"data\":\""
                + "x".repeat(8000) + "\"}")))));
        for (int index = 0; index < 5; index++) {
            messages.add(LlmMessage.assistant("后续轮次" + index, List.of()));
        }
        LlmRequest compressed = new ModelContextBudgetService(estimator, properties, json)
            .compactToolResults(context(messages), new LlmRequest(messages, List.of(), ThinkingMode.FAST));
        if (stage >= 2) {
            compressed = new ToolInteractionCollapseProcessor().collapse(compressed, 2, java.util.Set.of("a"));
        }
        if (stage == 3) {
            compressed = new FullContextSummaryProcessor(llm, estimator).summarize(compressed);
        }
        List<LlmMessage> restored = new ArrayList<>(codec.decode(codec.encode(compressed.messages())));
        restored.add(LlmMessage.user("下一个任务"));
        clearInvocations(llm);
        ToolSummaryCodec toolCodec = new ToolSummaryCodec(json);
        ModelContextManager manager = new ModelContextManager(
            new ModelContextBudgetService(estimator, properties, json),
            new ContextCompressionPlanner(estimator, properties), new ToolInteractionCollapseProcessor(),
            new FullContextSummaryProcessor(llm, estimator), new ToolSummaryBuilder(llm, json, toolCodec), toolCodec);
        LlmRequest result = manager.prepareRequest(context(restored), List.of(), ThinkingMode.FAST);
        assertThat(result.messages()).containsExactlyElementsOf(restored);
        verifyNoInteractions(llm);
    }

    /** 创建同轮事件，失败和未知状态通过原始工具正文保留。 */
    private ConversationEventEntity event(String type, long sequence, String content, String callId) {
        ConversationEventEntity event = new ConversationEventEntity();
        event.setTaskId("task");
        event.setModelRound(1);
        event.setEventType(type);
        event.setSequenceNo(sequence);
        event.setContent(content);
        event.setToolCallId(callId);
        event.setToolName("query");
        event.setToolArgumentsJson("{}");
        return event;
    }

    /** 创建问题模式任务，避免测试依赖外部服务。 */
    private AgentTaskEntity task() {
        AgentTaskEntity task = new AgentTaskEntity();
        task.setId("task");
        task.setConversationId("conversation");
        task.setProblemId("problem");
        task.setSystemPromptContent("新系统提示");
        return task;
    }

    /** 创建可压缩的真实执行上下文。 */
    private AgentExecutionContext context(List<LlmMessage> messages) {
        return new AgentExecutionContext("task", "conversation", 1L, 2L, messages,
            ConversationMode.PROBLEM, "problem", "executor", 1, System.nanoTime(),
            new ToolCallLimitTracker(new ToolCallProperties(), new ToolCallComparisonKeyGenerator(json)));
    }
}
