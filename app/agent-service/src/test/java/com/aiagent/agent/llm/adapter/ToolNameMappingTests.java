package com.aiagent.agent.llm.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.aiagent.agent.config.model.ModelExecutionScheduler;
import com.aiagent.agent.config.properties.AppProperties.ModelExecutionProperties;
import com.aiagent.agent.llm.model.LlmChunk;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolDefinition;
import com.aiagent.agent.tool.model.ToolResult;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

/** 验证供应商命名约束不会改变真实工具身份或破坏跨轮关联。 */
class ToolNameMappingTests {
    /** 点号、下划线和长名称不得通过简单替换混淆，合法名称保持兼容。 */
    @Test
    void mapsDistinctNamesWithoutMutatingDomainRequest() {
        LlmRequest request = request(List.of(), "rag.search_knowledge", "rag_search_knowledge", "中文".repeat(70));
        LlmRequest mapped = new ToolNameMapping(request).toModelRequest(request);
        assertThat(mapped.tools()).extracting(ToolDefinition::name).doesNotHaveDuplicates()
            .allMatch(name -> name.matches("[A-Za-z0-9_-]{1,64}"));
        assertThat(mapped.tools().get(1).name()).isEqualTo("rag_search_knowledge");
        assertThat(request.tools().get(0).name()).isEqualTo("rag.search_knowledge");
    }

    /** 本轮工具列表没有历史工具时，历史调用与结果仍一致转换并保留ID和快照。 */
    @Test
    void preservesHistoryAndRestoresCompleteCalls() {
        LlmRequest request = request(List.of(
            LlmMessage.assistant("", List.of(new ToolCall("call-1", "function", "rag.search_knowledge", "{}"))),
            LlmMessage.tool(List.of(new ToolResult("call-1", "rag.search_knowledge", "安全结果", "snapshot-1")))));
        ToolNameMapping mapping = new ToolNameMapping(request);
        LlmRequest mapped = mapping.toModelRequest(request);
        String alias = mapped.messages().get(0).toolCalls().get(0).name();
        assertThat(mapped.messages().get(1).toolResults().get(0).toolName()).isEqualTo(alias);
        assertThat(mapped.messages().get(1).toolResults().get(0).snapshotKey()).isEqualTo("snapshot-1");
        LlmChunk restored = mapping.toHarnessChunk(LlmChunk.completed(List.of(
            new ToolCall("call-2", "function", alias, "{\"query\":\"test\"}"))));
        assertThat(restored.toolCalls().get(0).name()).isEqualTo("rag.search_knowledge");
        assertThat(restored.toolCalls().get(0).id()).isEqualTo("call-2");
        assertThat(restored.toolCalls().get(0).arguments()).isEqualTo("{\"query\":\"test\"}");
    }

    /** 真实名称恰好占用生成的别名时拒绝歧义，不把调用路由到其他工具。 */
    @Test
    void rejectsAliasCollision() {
        LlmRequest first = request(List.of(), "rag.search_knowledge");
        String alias = new ToolNameMapping(first).toModelRequest(first).tools().get(0).name();
        assertThatThrownBy(() -> new ToolNameMapping(request(List.of(), "rag.search_knowledge", alias)))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("冲突");
    }

    /** 验证发给模型的是合法别名，真实流的结束块还原为Harness认识的名称。 */
    @Test
    void gatewayConvertsWireNamesAndRestoresToolCalls() {
        ChatModel model = mock(ChatModel.class);
        ModelExecutionScheduler scheduler = mock(ModelExecutionScheduler.class);
        when(scheduler.scheduler()).thenReturn(Schedulers.immediate());
        when(model.getOptions()).thenReturn(OpenAiChatOptions.builder().model("test-model").build());
        when(model.stream(any(Prompt.class))).thenAnswer(invocation -> {
            Prompt prompt = invocation.getArgument(0);
            OpenAiChatOptions options = (OpenAiChatOptions) prompt.getOptions();
            String name = options.getToolCallbacks().get(0).getToolDefinition().name();
            assertThat(name).matches("[A-Za-z0-9_-]{1,64}");
            AssistantMessage output = AssistantMessage.builder().content("").toolCalls(List.of(
                new AssistantMessage.ToolCall("call-3", "function", name, "{}"))).build();
            return Flux.just(new ChatResponse(List.of(new Generation(output))));
        });
        SpringAiLlmGateway gateway = new SpringAiLlmGateway(() -> model, scheduler, new ModelExecutionProperties());
        LlmChunk result = gateway.stream("test-task", 1, request(List.of(LlmMessage.user("测试")),
            "rag.search_knowledge")).blockLast();
        assertThat(result.toolCalls().get(0).name()).isEqualTo("rag.search_knowledge");
    }

    /** 构造只有公开元数据的测试请求，不连接真实模型。 */
    private LlmRequest request(List<LlmMessage> history, String... names) {
        return new LlmRequest(history, java.util.Arrays.stream(names)
            .map(name -> new ToolDefinition(name, "只读测试", "{\"type\":\"object\"}")).toList());
    }
}
