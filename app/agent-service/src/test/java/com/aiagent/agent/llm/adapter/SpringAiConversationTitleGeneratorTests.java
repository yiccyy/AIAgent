package com.aiagent.agent.llm.adapter;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.config.model.ModelExecutionScheduler;
import com.aiagent.agent.config.properties.AppProperties.LlmProperties;
import com.aiagent.agent.config.properties.AppProperties.ModelExecutionProperties;
import com.aiagent.agent.llm.model.LlmMessage;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 验证标题小模型适配器的模型隔离、成本约束和失败边界。 */
class SpringAiConversationTitleGeneratorTests {

    @Test
    void shouldGenerateTitleWithSmallModelRequestOptions() throws Exception {
        // 1、调用独立标题适配器；2、关闭工具和思考；3、限制最大输出 Token。
        ChatModel model = mock(ChatModel.class);
        ModelExecutionScheduler scheduler = immediateScheduler();
        LlmProperties llmProperties = new LlmProperties();
        llmProperties.setProvider("deepseek");
        llmProperties.setThinkingEnabled(true);
        when(model.getOptions()).thenReturn(OpenAiChatOptions.builder().model("small-model").build());
        when(model.call(any(Prompt.class))).thenReturn(response("订单超时排查"));
        SpringAiConversationTitleGenerator generator = new SpringAiConversationTitleGenerator(
            () -> model, scheduler, new ModelExecutionProperties(), llmProperties);

        String title = generator.generateTitleReactive(
            List.of(LlmMessage.system("只输出标题"), LlmMessage.user("排查订单超时")), 24).block();

        ArgumentCaptor<Prompt> captor = ArgumentCaptor.forClass(Prompt.class);
        verify(model).call(captor.capture());
        OpenAiChatOptions options = (OpenAiChatOptions) captor.getValue().getOptions();
        assertThat(title).isEqualTo("订单超时排查");
        assertThat(options.getModel()).isEqualTo("small-model");
        assertThat(options.getMaxTokens()).isEqualTo(24);
        assertThat(options.getToolCallbacks()).isEmpty();
        assertThat(options.getExtraBody()).containsEntry("thinking", Map.of("type", "disabled"));
    }

    @Test
    void shouldConvertTimeoutToTitleDependencyFailure() {
        // 1、模拟标题调用不返回；2、触发标题超时；3、验证错误不会伪装成主模型异常。
        ChatModel model = mock(ChatModel.class);
        ModelExecutionScheduler scheduler = mock(ModelExecutionScheduler.class);
        ModelExecutionProperties properties = new ModelExecutionProperties();
        properties.setRequestTimeout(Duration.ofMillis(20));
        when(scheduler.submitReactive(any())).thenReturn(Mono.never());
        SpringAiConversationTitleGenerator generator = new SpringAiConversationTitleGenerator(
            () -> model, scheduler, properties, new LlmProperties());

        assertThatThrownBy(() -> generator.generateTitleReactive(
            List.of(LlmMessage.user("排查订单超时")), 24).block())
            .isInstanceOf(AgentException.class)
            .hasMessage("标题模型响应超时");
    }

    @Test
    void shouldRejectToolProtocolMessages() throws Exception {
        // 1、传入标题能力不支持的消息；2、阻止工具协议进入小模型；
        // 3、不发起模型调用。
        ChatModel model = mock(ChatModel.class);
        when(model.getOptions()).thenReturn(OpenAiChatOptions.builder().model("small-model").build());
        SpringAiConversationTitleGenerator generator = new SpringAiConversationTitleGenerator(
            () -> model, immediateScheduler(), new ModelExecutionProperties(), new LlmProperties());

        assertThatThrownBy(() -> generator.generateTitleReactive(List.of(
            LlmMessage.assistant("处理中", List.of())), 24).block())
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("标题模型只接受系统消息和用户消息");
    }

    /** 创建立即执行的模型调度器，单元测试不引入真实线程池。 */
    @SuppressWarnings("unchecked")
    private ModelExecutionScheduler immediateScheduler() throws Exception {
        ModelExecutionScheduler scheduler = mock(ModelExecutionScheduler.class);
        when(scheduler.submitReactive(any())).thenAnswer(invocation -> {
            Callable<String> operation = invocation.getArgument(0);
            return Mono.just(operation.call());
        });
        return scheduler;
    }

    /** 创建只包含标题文本的 Spring AI 响应。 */
    private ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }
}
