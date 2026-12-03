package com.aiagent.agent.llm.adapter;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.config.model.ModelExecutionScheduler;
import com.aiagent.agent.config.properties.AppProperties.ModelExecutionProperties;
import com.aiagent.agent.config.properties.AppProperties.LlmProperties;
import com.aiagent.agent.llm.model.LlmChunk;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;
import com.aiagent.agent.llm.model.ThinkingMode;
import com.aiagent.agent.observability.HarnessLogCapture;
import com.aiagent.agent.task.entity.ModelCallUsageEntity;
import com.aiagent.agent.task.service.ModelUsagePersistenceService;
import com.aiagent.agent.tool.model.ToolDefinition;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;

/** 验证 Spring AI 只存在于模型适配器，核心模型响应已经转换为领域事件。 */
class SpringAiLlmGatewayTests {

    @Test
    void shouldConvertSpringAiResponseToDomainChunks() {
        // 1、准备 Spring AI 模型响应；2、通过适配器调用；3、验证核心只收到领域事件。
        ChatModel chatModel = mock(ChatModel.class);
        ModelExecutionScheduler scheduler = mock(ModelExecutionScheduler.class);
        when(scheduler.scheduler()).thenReturn(Schedulers.immediate());
        when(chatModel.getOptions()).thenReturn(OpenAiChatOptions.builder().model("qwen-plus").build());
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(
            response(new AssistantMessage("第一段")), response(new AssistantMessage("第二段"))));

        SpringAiLlmGateway gateway = new SpringAiLlmGateway(() -> chatModel, scheduler,
            new ModelExecutionProperties());
        LlmRequest request = new LlmRequest(List.of(LlmMessage.user("检查服务")),
            List.of(new ToolDefinition("service_status", "查询状态", "{}")));

        List<LlmChunk> chunks = gateway.stream("task-1", 1, request).collectList().block();

        assertThat(chunks).extracting(LlmChunk::text).containsExactly("第一段", "第二段", "");
        assertThat(chunks.get(2).completed()).isTrue();
    }

    @Test
    void shouldStopWhenStreamingModelExceedsConfiguredTimeout() {
        // 1、准备不结束的模型流；2、设置较短超时；3、验证适配器返回统一依赖异常。
        ChatModel chatModel = mock(ChatModel.class);
        ModelExecutionScheduler scheduler = mock(ModelExecutionScheduler.class);
        ModelExecutionProperties properties = new ModelExecutionProperties();
        properties.setStreamTimeout(java.time.Duration.ofMillis(20));
        when(scheduler.scheduler()).thenReturn(Schedulers.immediate());
        when(chatModel.getOptions()).thenReturn(OpenAiChatOptions.builder().model("qwen-plus").build());
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.never());

        SpringAiLlmGateway gateway = new SpringAiLlmGateway(() -> chatModel, scheduler, properties);
        LlmRequest request = new LlmRequest(List.of(LlmMessage.user("检查服务")), List.of());

        assertThatThrownBy(() -> gateway.stream("task-1", 1, request).blockLast())
            .isInstanceOf(AgentException.class)
            .hasMessage("模型响应超时，请稍后重试");
    }

    @Test
    void shouldApplyThinkingModePerRequest() {
        // 1、发送 FAST 请求；2、发送 DEEP 请求；3、验证每轮选项独立生成且参数正确。
        ChatModel chatModel = mock(ChatModel.class);
        ModelExecutionScheduler scheduler = mock(ModelExecutionScheduler.class);
        AtomicReference<Prompt> lastPrompt = new AtomicReference<>();
        when(scheduler.scheduler()).thenReturn(Schedulers.immediate());
        when(chatModel.getOptions()).thenReturn(OpenAiChatOptions.builder().model("qwen3.7-flash").build());
        when(chatModel.stream(any(Prompt.class))).thenAnswer(invocation -> {
            lastPrompt.set(invocation.getArgument(0));
            return Flux.just(response(new AssistantMessage("完成")));
        });
        SpringAiLlmGateway gateway = new SpringAiLlmGateway(() -> chatModel, scheduler,
            new ModelExecutionProperties());

        gateway.stream("task-1", 1, new LlmRequest(List.of(LlmMessage.user("检查服务")), List.of(),
            ThinkingMode.FAST)).blockLast();
        OpenAiChatOptions fastOptions = (OpenAiChatOptions) lastPrompt.get().getOptions();
        gateway.stream("task-1", 2, new LlmRequest(List.of(LlmMessage.user("继续检查")), List.of(),
            ThinkingMode.DEEP)).blockLast();
        OpenAiChatOptions deepOptions = (OpenAiChatOptions) lastPrompt.get().getOptions();

        assertThat(fastOptions.getExtraBody()).containsEntry("enable_thinking", false);
        assertThat(deepOptions.getExtraBody()).containsEntry("enable_thinking", true)
            .containsEntry("thinking_budget", 4096);
    }

    @Test
    void shouldKeepThinkingEnabledWhenProviderRequiresIt() {
        // 1、打开提供方级思考开关；2、发送 FAST 请求；3、验证不会发出供应商拒绝的 false 参数。
        ChatModel chatModel = mock(ChatModel.class);
        ModelExecutionScheduler scheduler = mock(ModelExecutionScheduler.class);
        LlmProperties properties = new LlmProperties();
        // 该用例专门验证通义协议，不依赖运行环境选择的默认提供方。
        properties.setProvider("qwen");
        properties.setThinkingEnabled(true);
        AtomicReference<Prompt> lastPrompt = new AtomicReference<>();
        when(scheduler.scheduler()).thenReturn(Schedulers.immediate());
        when(chatModel.getOptions()).thenReturn(OpenAiChatOptions.builder().model("qwen3.8-2.4t-a95b").build());
        when(chatModel.stream(any(Prompt.class))).thenAnswer(invocation -> {
            lastPrompt.set(invocation.getArgument(0));
            return Flux.just(response(new AssistantMessage("完成")));
        });
        SpringAiLlmGateway gateway = new SpringAiLlmGateway(() -> chatModel, scheduler,
            new ModelExecutionProperties(), properties);

        gateway.stream("task-1", 1, new LlmRequest(List.of(LlmMessage.user("检查服务")), List.of(),
            ThinkingMode.FAST)).blockLast();

        OpenAiChatOptions options = (OpenAiChatOptions) lastPrompt.get().getOptions();
        assertThat(options.getExtraBody()).containsEntry("enable_thinking", true)
            .doesNotContainKey("thinking_budget");
    }

    private ChatResponse response(AssistantMessage message) {
        return new ChatResponse(List.of(new Generation(message)));
    }

    @Test
    void shouldLogOnlyLatestUsageWithoutResponseContent() {
        // 1、模拟累计用量和末尾空统计；2、执行模型流；3、验证只记录最后有效用量且无正文。
        ChatModel model = mock(ChatModel.class);
        ModelExecutionScheduler scheduler = mock(ModelExecutionScheduler.class);
        when(scheduler.scheduler()).thenReturn(Schedulers.immediate());
        when(model.getOptions()).thenReturn(OpenAiChatOptions.builder().model("test-model").build());
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(usageResponse(10, 1),
            usageResponse(10, 5), usageResponse(0, 0)));
        SpringAiLlmGateway gateway = new SpringAiLlmGateway(() -> model, scheduler, new ModelExecutionProperties());
        try (HarnessLogCapture capture = new HarnessLogCapture()) {
            gateway.stream("usage-task", 2, new LlmRequest(List.of(LlmMessage.user("用户私密内容")), List.of()))
                .blockLast();
            assertThat(capture.events("MODEL_USAGE")).singleElement().satisfies(event -> {
                assertThat(event.path("taskId").asText()).isEqualTo("usage-task");
                assertThat(event.path("modelRequestNumber").asInt()).isEqualTo(2);
                assertThat(event.path("completionTokens").asInt()).isEqualTo(5);
                assertThat(event.path("totalTokens").asInt()).isEqualTo(15);
            });
            assertThat(String.join("", capture.messages())).doesNotContain("用户私密内容", "模型私密内容");
        }
    }

    @Test
    void shouldPersistProviderUsageByTaskAndModelRound() {
        // 1、模拟供应商用量；2、完成模型流；3、验证任务和轮次维度的持久化数据。
        ChatModel model = mock(ChatModel.class);
        ModelExecutionScheduler scheduler = mock(ModelExecutionScheduler.class);
        ModelUsagePersistenceService persistenceService = mock(ModelUsagePersistenceService.class);
        when(scheduler.scheduler()).thenReturn(Schedulers.immediate());
        when(model.getOptions()).thenReturn(OpenAiChatOptions.builder().model("test-model").build());
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(usageResponse(100, 20)));
        when(persistenceService.saveReactive(any(ModelCallUsageEntity.class))).thenReturn(Mono.empty());
        SpringAiLlmGateway gateway = new SpringAiLlmGateway(() -> model, scheduler,
            new ModelExecutionProperties(), persistenceService);

        gateway.stream("usage-task", 3, new LlmRequest(List.of(LlmMessage.user("检查服务")), List.of()))
            .blockLast();

        ArgumentCaptor<ModelCallUsageEntity> captor = ArgumentCaptor.forClass(ModelCallUsageEntity.class);
        verify(persistenceService).saveReactive(captor.capture());
        assertThat(captor.getValue().getTaskId()).isEqualTo("usage-task");
        assertThat(captor.getValue().getModelRequestNumber()).isEqualTo(3);
        assertThat(captor.getValue().getPromptTokens()).isEqualTo(100);
        assertThat(captor.getValue().getCompletionTokens()).isEqualTo(20);
        assertThat(captor.getValue().getTotalTokens()).isEqualTo(120);
    }

    @Test
    void shouldPersistFailedModelCallWithoutChangingOriginalFailure() {
        // 1、模拟模型异常；2、验证原异常继续返回；3、验证失败调用被观测记录。
        ChatModel model = mock(ChatModel.class);
        ModelExecutionScheduler scheduler = mock(ModelExecutionScheduler.class);
        ModelUsagePersistenceService persistenceService = mock(ModelUsagePersistenceService.class);
        when(scheduler.scheduler()).thenReturn(Schedulers.immediate());
        when(model.getOptions()).thenReturn(OpenAiChatOptions.builder().model("test-model").build());
        when(model.stream(any(Prompt.class))).thenReturn(Flux.error(new IllegalStateException("供应商失败")));
        when(persistenceService.saveReactive(any(ModelCallUsageEntity.class))).thenReturn(Mono.empty());
        SpringAiLlmGateway gateway = new SpringAiLlmGateway(() -> model, scheduler,
            new ModelExecutionProperties(), persistenceService);

        assertThatThrownBy(() -> gateway.stream("failed-task", 1,
            new LlmRequest(List.of(LlmMessage.user("检查服务")), List.of())).blockLast())
            .isInstanceOf(IllegalStateException.class).hasMessage("供应商失败");

        ArgumentCaptor<ModelCallUsageEntity> captor = ArgumentCaptor.forClass(ModelCallUsageEntity.class);
        verify(persistenceService).saveReactive(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo("FAILED");
        assertThat(captor.getValue().getUsageSource()).isEqualTo("UNAVAILABLE");
        assertThat(captor.getValue().getErrorType()).isEqualTo("IllegalStateException");
    }

    /** 构造供应商返回的累计用量快照，覆盖流式接口多次返回用量的情况。 */
    private ChatResponse usageResponse(int input, int output) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage("模型私密内容"))),
            ChatResponseMetadata.builder().usage(new DefaultUsage(input, output)).build());
    }
}
