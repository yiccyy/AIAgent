package com.aiagent.agent.llm.adapter;

import com.aiagent.agent.client.OpenAiToolCallStreamInterceptor;
import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.config.model.ModelExecutionScheduler;
import com.aiagent.agent.config.properties.AppProperties.LlmProperties;
import com.aiagent.agent.config.properties.AppProperties.ModelExecutionProperties;
import com.aiagent.agent.config.properties.AppProperties.TitleModelProperties;
import com.aiagent.agent.llm.ConversationTitleGenerator;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.ModelCallScope;
import com.aiagent.agent.observability.management.ObservedModelCall;
import com.aiagent.agent.observability.management.ModelObservationMetadata;
import com.aiagent.agent.observability.management.RuntimeObservationRecorder;
import com.aiagent.agent.observability.HarnessLog;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/** Spring AI 会话标题适配器，把独立小模型收敛在标题能力边界内。 */
@Slf4j
@Component
public class SpringAiConversationTitleGenerator implements ConversationTitleGenerator {

    private final Supplier<ChatModel> chatModelSupplier;
    private final AutoCloseable modelResource;
    private final ModelExecutionScheduler modelExecutionScheduler;
    private final ModelExecutionProperties modelExecutionProperties;
    private final LlmProperties llmProperties;
    private final String modelName;
    private RuntimeObservationRecorder observation;

    /** 标题与主模型使用同一观测边界，但保留独立用途和真实模型名称。 */
    @Autowired(required = false)
    public void setObservation(RuntimeObservationRecorder value) {
        observation = value;
    }

    /**
     * 创建标题小模型。
     *
     * <p>执行步骤：1、复用供应商连接；2、按 app.title-model 选择模型；
     * 3、强制关闭思考。</p>
     */
    @Autowired
    public SpringAiConversationTitleGenerator(LlmProperties llmProperties,
        TitleModelProperties titleModelProperties, ModelExecutionScheduler modelExecutionScheduler,
        ModelExecutionProperties modelExecutionProperties, OpenAiToolCallStreamInterceptor streamInterceptor) {
        this(new OpenAiChatModelResource(llmProperties, titleModelProperties.getModel(), false,
                streamInterceptor), modelExecutionScheduler, modelExecutionProperties, llmProperties);
    }

    /** 使用指定模型资源，供适配器测试和资源生命周期管理复用。 */
    SpringAiConversationTitleGenerator(OpenAiChatModelResource modelResource,
        ModelExecutionScheduler modelExecutionScheduler, ModelExecutionProperties modelExecutionProperties,
        LlmProperties llmProperties) {
        this(modelResource::chatModel, modelResource, modelExecutionScheduler,
            modelExecutionProperties, llmProperties, modelResource.chatModel().getOptions().getModel());
    }

    /** 使用测试模型供应函数验证标题请求，不创建真实供应商连接。 */
    SpringAiConversationTitleGenerator(Supplier<ChatModel> chatModelSupplier,
        ModelExecutionScheduler modelExecutionScheduler, ModelExecutionProperties modelExecutionProperties,
        LlmProperties llmProperties) {
        this(chatModelSupplier, null, modelExecutionScheduler, modelExecutionProperties, llmProperties, null);
    }

    /** 初始化标题模型依赖，业务服务不会接触模型名或供应商参数。 */
    private SpringAiConversationTitleGenerator(Supplier<ChatModel> chatModelSupplier,
        AutoCloseable modelResource, ModelExecutionScheduler modelExecutionScheduler,
        ModelExecutionProperties modelExecutionProperties, LlmProperties llmProperties, String modelName) {
        this.chatModelSupplier = chatModelSupplier;
        this.modelResource = modelResource;
        this.modelExecutionScheduler = modelExecutionScheduler;
        this.modelExecutionProperties = modelExecutionProperties;
        this.llmProperties = llmProperties;
        this.modelName = modelName;
    }

    /** 1、创建无工具请求；2、在线程池调用小模型；3、把超时转换为统一依赖异常。 */
    @Override
    public Mono<String> generateTitleReactive(List<LlmMessage> messages, int maxOutputTokens) {
        return generateTitleReactive(messages, maxOutputTokens, null);
    }

    /** 1、捕获来源；2、供应商调用前后记录；3、取消时保留远端不确定状态。 */
    @Override
    public Mono<String> generateTitleReactive(List<LlmMessage> messages, int maxOutputTokens, ModelCallScope scope) {
        return Mono.defer(() -> titleRequest(messages, maxOutputTokens, scope));
    }

    private Mono<String> titleRequest(List<LlmMessage> messages, int maxOutputTokens, ModelCallScope scope) {
        long startedNanos = System.nanoTime();
        AtomicReference<ObservedModelCall> startedCall = new AtomicReference<>();
        HarnessLog.event("TITLE_MODEL_REQUEST", null).field("provider", llmProperties.getProvider())
            .field("model", modelName).field("messageCount", messages.size())
            .field("maxOutputTokens", maxOutputTokens).info();
        return modelExecutionScheduler.submitReactive(() -> {
            ChatModel chatModel = getChatModel();
            Prompt prompt = createPrompt(chatModel, messages, maxOutputTokens);
            ObservedModelCall call = scope == null || observation == null ? null : new ObservedModelCall(scope,
                ModelObservationMetadata.capture(prompt, chatModel.getOptions(), llmProperties), null);
            startedCall.set(call);
            Supplier<ChatResponse> operation = () -> chatModel.call(prompt);
            return readTextResponse(observation == null || call == null ? operation.get()
                : observation.invoke(call, operation));
        }).timeout(modelExecutionProperties.getRequestTimeout())
            .onErrorMap(TimeoutException.class,
                exception -> AgentException.dependencyUnavailable("标题模型响应超时", exception))
            .doOnSuccess(ignored -> logFinished(startedNanos, "SUCCESS", null))
            .doOnError(exception -> logFinished(startedNanos, "FAILED", exception)).doFinally(signal -> {
                ObservedModelCall call = startedCall.get();
                if (signal == reactor.core.publisher.SignalType.CANCEL && observation != null && call != null) {
                    observation.cancel(call);
                }
            });
    }

    /** 为标题模型创建无工具、无思考且最大输出受限的请求。 */
    private Prompt createPrompt(ChatModel chatModel, List<LlmMessage> messages, int maxOutputTokens) {
        if (!(chatModel.getOptions() instanceof ToolCallingChatOptions defaultOptions)) {
            throw AgentException.dependencyUnavailable("当前标题模型不支持标题参数");
        }
        ToolCallingChatOptions options = defaultOptions.mutate().toolCallbacks(List.of()).build();
        if (defaultOptions instanceof OpenAiChatOptions openAiOptions) {
            options = openAiOptions.mutate().toolCallbacks(List.of()).maxTokens(maxOutputTokens)
                .extraBody(createDisabledThinkingOptions()).build();
        }
        return new Prompt(messages.stream().map(this::toSpringMessage).toList(), options);
    }

    /** 标题提示词只允许系统消息和用户消息，避免工具协议意外进入辅助模型。 */
    private Message toSpringMessage(LlmMessage message) {
        return switch (message.role()) {
            case SYSTEM -> new SystemMessage(message.content());
            case USER -> new UserMessage(message.content());
            case ASSISTANT, TOOL -> throw new IllegalArgumentException(
                "标题模型只接受系统消息和用户消息");
        };
    }

    /** 标题是低成本辅助任务，主模型是否启用思考都不会传递到标题模型。 */
    private Map<String, Object> createDisabledThinkingOptions() {
        return "deepseek".equals(llmProperties.getProvider())
            ? Map.of("thinking", Map.of("type", "disabled"))
            : Map.of("enable_thinking", false);
    }

    /** 读取标题文本并拒绝空响应，失败后由上层保留确定性兜底标题。 */
    private String readTextResponse(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            throw AgentException.dependencyUnavailable("标题模型没有返回会话标题");
        }
        String content = response.getResult().getOutput().getText();
        if (content == null || content.isBlank()) {
            throw AgentException.dependencyUnavailable("标题模型没有返回会话标题");
        }
        return content.trim();
    }

    /** 获取标题模型，装配缺失时转换为统一依赖异常。 */
    private ChatModel getChatModel() {
        ChatModel chatModel = chatModelSupplier.get();
        if (chatModel == null) {
            throw AgentException.dependencyUnavailable("未启用标题模型，请检查模型配置");
        }
        return chatModel;
    }

    /** 记录不含提示词和标题正文的安全元数据，便于确认实际小模型和失败边界。 */
    private void logFinished(long startedNanos, String status, Throwable exception) {
        HarnessLog.Entry event = HarnessLog.event("TITLE_MODEL_FINISHED", null)
            .field("provider", llmProperties.getProvider()).field("model", modelName)
            .field("status", status)
            .field("durationMs", java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(
                System.nanoTime() - startedNanos));
        if (exception == null) {
            event.info();
            return;
        }
        event.field("exceptionType", exception.getClass().getSimpleName()).error();
    }

    /** 释放标题模型独立持有的客户端资源。 */
    @PreDestroy
    public void close() {
        if (modelResource == null) {
            return;
        }
        try {
            modelResource.close();
        } catch (Exception exception) {
            log.warn("标题模型客户端资源释放失败", exception);
        }
    }
}
