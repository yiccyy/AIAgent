package com.aiagent.agent.llm.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.aiagent.agent.config.model.ModelExecutionScheduler;
import com.aiagent.agent.config.properties.AppProperties.LlmProperties;
import com.aiagent.agent.config.properties.AppProperties.ModelExecutionProperties;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;
import com.aiagent.agent.observability.management.ObservedModelCall;
import com.aiagent.agent.observability.management.RuntimeObservationRecorder;
import com.aiagent.agent.task.entity.ModelCallUsageEntity;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

/** 完整观测在适配边界收口，旧表不可用也不能丢实际请求摘要与已知供应商用量。 */
class SpringAiObservationTests {
    @Test
    void mainCallCarriesActualPromptConfigAndExplicitProviderVersionWithoutLegacyWriter() {
        ChatModel model = model();
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response()));
        RuntimeObservationRecorder recorder = mock(RuntimeObservationRecorder.class);
        SpringAiLlmGateway gateway = gateway(model, recorder);
        gateway.stream("test-task", 1, request()).blockLast();
        ArgumentCaptor<ObservedModelCall> call = ArgumentCaptor.forClass(ObservedModelCall.class);
        verify(recorder).startMain(call.capture());
        assertThat(call.getValue().getPromptHash()).matches("[a-f0-9]{64}");
        assertThat(call.getValue().getConfigHash()).matches("[a-f0-9]{64}");
        assertThat(call.getValue().getModel()).isEqualTo("actual-request-model");
        assertThat(call.getValue().getModelVersion()).isEqualTo("provider-revision-test");
        ArgumentCaptor<ModelCallUsageEntity> usage = ArgumentCaptor.forClass(ModelCallUsageEntity.class);
        verify(recorder).finishMain(same(call.getValue()), usage.capture());
        assertThat(usage.getValue().getStatus()).isEqualTo("SUCCEEDED");
        assertThat(usage.getValue().getPromptTokens()).isEqualTo(12);
    }

    @Test
    void streamFailureKeepsAlreadyReceivedProviderUsageWithFailedTerminal() {
        ChatModel model = model();
        when(model.stream(any(Prompt.class))).thenReturn(Flux.concat(Flux.just(response()),
            Flux.error(new IllegalStateException("测试供应商失败"))));
        RuntimeObservationRecorder recorder = mock(RuntimeObservationRecorder.class);
        SpringAiLlmGateway gateway = gateway(model, recorder);
        assertThatThrownBy(() -> gateway.stream("test-task", 2, request()).blockLast())
            .isInstanceOf(IllegalStateException.class).hasMessage("测试供应商失败");
        ArgumentCaptor<ModelCallUsageEntity> usage = ArgumentCaptor.forClass(ModelCallUsageEntity.class);
        verify(recorder).finishMain(any(ObservedModelCall.class), usage.capture());
        assertThat(usage.getValue().getStatus()).isEqualTo("FAILED");
        assertThat(usage.getValue().getUsageSource()).isEqualTo("PROVIDER");
        assertThat(usage.getValue().getPromptTokens()).isEqualTo(12);
        assertThat(usage.getValue().getCompletionTokens()).isEqualTo(3);
    }

    @Test
    void schedulerRejectionBeforeSubscriptionDoesNotInventModelCall() {
        ChatModel model = model();
        ModelExecutionScheduler scheduler = mock(ModelExecutionScheduler.class);
        when(scheduler.scheduler()).thenReturn(Schedulers.fromExecutor(operation -> {
            throw new java.util.concurrent.RejectedExecutionException("测试队列拒绝");
        }));
        RuntimeObservationRecorder recorder = mock(RuntimeObservationRecorder.class);
        SpringAiLlmGateway gateway = new SpringAiLlmGateway(() -> model, scheduler,
            new ModelExecutionProperties(), new LlmProperties());
        gateway.setRuntimeObservation(recorder);
        assertThatThrownBy(() -> gateway.stream("test-task", 3, request()).blockLast())
            .isInstanceOf(java.util.concurrent.RejectedExecutionException.class);
        verify(model, never()).stream(any(Prompt.class));
        verifyNoInteractions(recorder);
    }

    private ChatModel model() {
        ChatModel model = mock(ChatModel.class);
        when(model.getOptions()).thenReturn(OpenAiChatOptions.builder().model("actual-request-model").build());
        return model;
    }

    private SpringAiLlmGateway gateway(ChatModel model, RuntimeObservationRecorder recorder) {
        ModelExecutionScheduler scheduler = mock(ModelExecutionScheduler.class);
        when(scheduler.scheduler()).thenReturn(Schedulers.immediate());
        SpringAiLlmGateway gateway = new SpringAiLlmGateway(() -> model, scheduler,
            new ModelExecutionProperties(), new LlmProperties());
        gateway.setRuntimeObservation(recorder);
        return gateway;
    }

    private LlmRequest request() {
        return new LlmRequest(List.of(LlmMessage.system("测试系统约束"), LlmMessage.user("测试用户内容")), List.of());
    }

    private ChatResponse response() {
        return new ChatResponse(List.of(new Generation(new AssistantMessage("测试响应"))),
            ChatResponseMetadata.builder().usage(new DefaultUsage(12, 3))
                .keyValue("model_version", "provider-revision-test").build());
    }
}
