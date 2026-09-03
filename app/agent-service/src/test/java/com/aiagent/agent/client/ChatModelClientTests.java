package com.aiagent.agent.client;

import com.aiagent.agent.config.properties.AppProperties.ModelExecutionProperties;
import com.aiagent.agent.common.exception.AgentErrorCode;
import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.config.model.ModelExecutionScheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

/**
 * 验证模型参数与流式调用边界。
 */
@ExtendWith(OutputCaptureExtension.class)
class ChatModelClientTests {

    @Test
    @SuppressWarnings("unchecked")
    void shouldPreserveModelSpecificOptionsWhenAddingMcpTools() {
        // 1. 准备 OpenAI 兼容模型参数；2. 追加 MCP 工具并执行流式调用；
        // 3. 验证请求仍使用模型专属参数类型。
        ObjectProvider<ChatModel> chatModelProvider = mock(ObjectProvider.class);
        ChatModel chatModel = mock(ChatModel.class);
        ChatResponse chatResponse = mock(ChatResponse.class);
        ToolCallback mcpTool = mock(ToolCallback.class);
        ToolDefinition toolDefinition = ToolDefinition.builder().name("service_status")
            .description("查询服务状态").inputSchema("{\"type\":\"object\"}").build();
        OpenAiChatOptions defaultOptions = OpenAiChatOptions.builder().model("qwen-plus").temperature(0.2).build();
        when(chatModelProvider.getIfAvailable()).thenReturn(chatModel);
        when(chatModel.getOptions()).thenReturn(defaultOptions);
        when(mcpTool.getToolDefinition()).thenReturn(toolDefinition);
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(chatResponse));
        ChatModelClient client = new ChatModelClient(chatModelProvider, mock(ModelExecutionScheduler.class),
            new ModelExecutionProperties());

        StepVerifier.create(client.streamModelResponse(
                "task-1", 1, List.of(new UserMessage("你好")), List.of(mcpTool)))
            .expectNext(chatResponse)
            .verifyComplete();

        ArgumentCaptor<Prompt> promptCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).stream(promptCaptor.capture());
        assertThat(promptCaptor.getValue().getOptions()).isInstanceOfSatisfying(OpenAiChatOptions.class, options -> {
            assertThat(options.getModel()).isEqualTo("qwen-plus");
            assertThat(options.getTemperature()).isEqualTo(0.2);
            assertThat(options.getToolCallbacks()).containsExactly(mcpTool);
        });
        assertThat(defaultOptions.getToolCallbacks()).isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldLogOnlySafeModelRequestMetadata(CapturedOutput output) {
        // 1. 构造包含敏感参数和结果的消息；2. 发起模型流；
        // 3. 验证日志只包含请求信息，不包含提示词内容。
        ObjectProvider<ChatModel> chatModelProvider = mock(ObjectProvider.class);
        ChatModel chatModel = mock(ChatModel.class);
        ToolCallback mcpTool = mock(ToolCallback.class);
        ToolDefinition toolDefinition = ToolDefinition.builder().name("service_status")
            .description("查询服务状态").inputSchema("{\"type\":\"object\"}").build();
        ChatResponse chatResponse = mock(ChatResponse.class);
        when(chatModelProvider.getIfAvailable()).thenReturn(chatModel);
        when(chatModel.getOptions()).thenReturn(OpenAiChatOptions.builder().model("qwen-plus").build());
        when(mcpTool.getToolDefinition()).thenReturn(toolDefinition);
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(chatResponse));
        ChatModelClient client = new ChatModelClient(chatModelProvider, mock(ModelExecutionScheduler.class),
            new ModelExecutionProperties());

        client.streamModelResponse("task-1", 2,
            List.of(new SystemMessage("系统约束"), new UserMessage("检查服务状态"),
            new UserMessage("工具调用结果"), new UserMessage("继续检查")), List.of(mcpTool)).blockLast();

        assertThat(output).contains(
                "模型请求，taskId=task-1，modelRequestNumber=2，messageCount=4，toolCount=1")
            .contains("toolNames=service_status")
            .contains("模型首 Token 耗时，taskId=task-1，modelRequestNumber=2，elapsedMs=");
        assertThat(output).doesNotContain("系统约束", "检查服务状态", "order-service", "{\"status\":\"UP\"}");
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldRemoveToolsForFinalAnswerOnlyRound() {
        // 1. 准备带默认参数的模型；2. 使用空工具列表调用；3. 验证请求明确不携带工具。
        ObjectProvider<ChatModel> chatModelProvider = mock(ObjectProvider.class);
        ChatModel chatModel = mock(ChatModel.class);
        ChatResponse chatResponse = mock(ChatResponse.class);
        when(chatModelProvider.getIfAvailable()).thenReturn(chatModel);
        when(chatModel.getOptions()).thenReturn(OpenAiChatOptions.builder().model("qwen-plus").build());
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(chatResponse));
        ChatModelClient client = new ChatModelClient(chatModelProvider, mock(ModelExecutionScheduler.class),
            new ModelExecutionProperties());

        client.streamModelResponse("task-2", 3, List.of(new UserMessage("请总结")), List.of()).blockLast();

        ArgumentCaptor<Prompt> promptCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).stream(promptCaptor.capture());
        assertThat(promptCaptor.getValue().getOptions())
            .isInstanceOfSatisfying(OpenAiChatOptions.class,
                options -> assertThat(options.getToolCallbacks()).isEmpty());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldRejectModelWithoutToolCallingOptions() {
        // 1. 准备不支持工具调用的模型参数；2. 发起模型流；3. 验证明示依赖不可用。
        ObjectProvider<ChatModel> chatModelProvider = mock(ObjectProvider.class);
        ChatModel chatModel = mock(ChatModel.class);
        when(chatModelProvider.getIfAvailable()).thenReturn(chatModel);
        when(chatModel.getOptions()).thenReturn(ChatOptions.builder().model("test-model").build());
        ChatModelClient client = new ChatModelClient(chatModelProvider, mock(ModelExecutionScheduler.class),
            new ModelExecutionProperties());

        assertThatThrownBy(() -> client.streamModelResponse(
            "task-1", 1, List.of(new UserMessage("你好")), List.of()))
            .isInstanceOf(AgentException.class)
            .extracting(exception -> ((AgentException) exception).getErrorCode())
            .isEqualTo(AgentErrorCode.DEPENDENCY_UNAVAILABLE);
    }
}
