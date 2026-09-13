package com.aiagent.agent.llm.adapter;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.client.OpenAiToolCallStreamInterceptor;
import com.aiagent.agent.config.model.ModelExecutionScheduler;
import com.aiagent.agent.config.properties.AppProperties.LlmProperties;
import com.aiagent.agent.config.properties.AppProperties.ModelExecutionProperties;
import com.aiagent.agent.context.ContextTokenEstimator;
import com.aiagent.agent.llm.Llm;
import com.aiagent.agent.llm.model.LlmChunk;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;
import com.aiagent.agent.llm.model.ThinkingMode;
import com.aiagent.agent.observability.HarnessLog;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolDefinition;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import jakarta.annotation.PreDestroy;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Spring AI 模型适配器，把框架和供应商协议转换成 Agent 自己的模型接口。 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "app.llm", name = "provider", havingValue = "qwen", matchIfMissing = true)
public class SpringAiLlmGateway implements Llm {

    /** 延迟获取模型，避免服务启动时提前依赖供应商连接。 */
    private final Supplier<ChatModel> chatModelSupplier;
    /** 无状态 Token 估算器，用于记录每轮模型请求的输入规模，不改变请求内容。 */
    private static final ContextTokenEstimator CONTEXT_TOKEN_ESTIMATOR = new ContextTokenEstimator();
    private final AutoCloseable modelResource;
    private final ModelExecutionScheduler modelExecutionScheduler;
    private final ModelExecutionProperties modelExecutionProperties;
    private final LlmProperties llmProperties;

    /** 使用统一 app.llm 配置创建当前模型，作为现有百炼模型的适配入口。 */
    @Autowired
    public SpringAiLlmGateway(LlmProperties properties,
        ModelExecutionScheduler modelExecutionScheduler, ModelExecutionProperties modelExecutionProperties,
        OpenAiToolCallStreamInterceptor streamInterceptor) {
        this(new OpenAiChatModelResource(properties, streamInterceptor), modelExecutionScheduler,
            modelExecutionProperties, properties);
    }

    /** 使用指定模型资源，复用统一的消息和工具调用归一化逻辑。 */
    SpringAiLlmGateway(OpenAiChatModelResource modelResource,
        ModelExecutionScheduler modelExecutionScheduler, ModelExecutionProperties modelExecutionProperties) {
        this(modelResource, modelExecutionScheduler, modelExecutionProperties, null);
    }

    /** 使用指定模型资源和提供方配置，支持每轮覆盖思考模式。 */
    SpringAiLlmGateway(OpenAiChatModelResource modelResource,
        ModelExecutionScheduler modelExecutionScheduler, ModelExecutionProperties modelExecutionProperties,
        LlmProperties llmProperties) {
        this(modelResource::chatModel, modelResource, modelExecutionScheduler, modelExecutionProperties,
            llmProperties);
    }

    /** 使用测试模型供应函数，验证适配逻辑时不创建真实供应商客户端。 */
    SpringAiLlmGateway(Supplier<ChatModel> chatModelSupplier,
        ModelExecutionScheduler modelExecutionScheduler, ModelExecutionProperties modelExecutionProperties) {
        this(chatModelSupplier, null, modelExecutionScheduler, modelExecutionProperties, null);
    }

    /** 初始化模型调用依赖和资源生命周期。 */
    private SpringAiLlmGateway(Supplier<ChatModel> chatModelSupplier, AutoCloseable modelResource,
        ModelExecutionScheduler modelExecutionScheduler, ModelExecutionProperties modelExecutionProperties,
        LlmProperties llmProperties) {
        this.chatModelSupplier = chatModelSupplier;
        this.modelResource = modelResource;
        this.modelExecutionScheduler = modelExecutionScheduler;
        this.modelExecutionProperties = modelExecutionProperties;
        this.llmProperties = llmProperties;
    }

    /** 流式调用步骤：1、构造供应商请求；2、归一化响应块；
     * 3、补充完整工具调用结束事件；模型供应商差异全部在适配器内收敛。 */
    @Override
    public Flux<LlmChunk> stream(String taskId, int modelRequestNumber, LlmRequest request) {
        ChatModel chatModel = getChatModel();
        Prompt prompt = createPrompt(chatModel, request);
        logModelRequest(taskId, modelRequestNumber, request);
        long startedNanos = System.nanoTime();
        AtomicBoolean firstTextLogged = new AtomicBoolean();
        AtomicInteger chunkCount = new AtomicInteger();
        AtomicLong lastChunkNanos = new AtomicLong(-1);
        return Flux.defer(() -> streamAndNormalize(chatModel, prompt, taskId, modelRequestNumber))
            .timeout(modelExecutionProperties.getStreamTimeout())
            .onErrorMap(TimeoutException.class,
                exception -> AgentException.dependencyUnavailable("模型响应超时，请稍后重试", exception))
            .doOnNext(chunk -> {
                chunkCount.incrementAndGet();
                lastChunkNanos.set(System.nanoTime());
                if (chunk.text() != null && !chunk.text().isEmpty()
                    && firstTextLogged.compareAndSet(false, true)) {
                    HarnessLog.event("MODEL_FIRST_TEXT", taskId).field("modelRequestNumber", modelRequestNumber)
                        .field("durationMs", elapsedMillis(startedNanos)).info();
                }
            })
            .doOnError(exception -> HarnessLog.event("MODEL_STREAM_FAILED", taskId)
                .field("modelRequestNumber", modelRequestNumber).field("durationMs", elapsedMillis(startedNanos))
                .field("chunkCount", chunkCount.get()).field("lastChunkGapMs", gapMillis(lastChunkNanos))
                .field("exceptionType", exception.getClass().getSimpleName()).error())
            .doFinally(signal -> {
                if (signal != reactor.core.publisher.SignalType.ON_ERROR) {
                    HarnessLog.event("MODEL_STREAM_FINISHED", taskId)
                        .field("modelRequestNumber", modelRequestNumber).field("signal", signal)
                        .field("durationMs", elapsedMillis(startedNanos)).field("chunkCount", chunkCount.get()).info();
                }
            })
            .subscribeOn(modelExecutionScheduler.scheduler());
    }

    /** 在线程池中调用摘要模型，保持摘要调用和 Agent 模型调用使用同一适配边界。 */
    @Override
    public Mono<String> generateSummaryReactive(List<LlmMessage> messages) {
        return Mono.fromCallable(() -> generateSummary(messages));
    }

    /** 同步生成摘要，供同步任务上下文构建流程调用。 */
    @Override
    public String generateSummary(List<LlmMessage> messages) {
        return modelExecutionScheduler.submitAndWait(() -> {
            ChatResponse response = getChatModel().call(new Prompt(toSpringMessages(messages)));
            if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
                throw AgentException.dependencyUnavailable("模型没有返回会话摘要");
            }
            String content = response.getResult().getOutput().getText();
            if (content == null || content.isBlank()) {
                throw AgentException.dependencyUnavailable("模型返回了空会话摘要");
            }
            return content.trim();
        }, modelExecutionProperties.getRequestTimeout());
    }

    /** 检查当前应用的模型是否已经装配。 */
    @Override
    public void checkConfigured() {
        getChatModel();
    }

    /** 释放当前提供方客户端，避免统一配置改造后遗留 HTTP 连接资源。 */
    @PreDestroy
    public void close() {
        if (modelResource == null) {
            return;
        }
        try {
            modelResource.close();
        } catch (Exception exception) {
            log.warn("模型客户端资源释放失败", exception);
        }
    }

    /** 将供应商流转换为文本增量和完整工具调用事件，避免核心流程处理分片协议。 */
    private Flux<LlmChunk> streamAndNormalize(ChatModel chatModel, Prompt prompt, String taskId,
        int modelRequestNumber) {
        return Flux.<LlmChunk>defer(() -> {
            Map<String, ToolCallAccumulator> toolCalls = new LinkedHashMap<>();
            Map<Integer, String> positionKeys = new HashMap<>();
            AtomicReference<Usage> latestUsage = new AtomicReference<>();
            return chatModel.stream(prompt)
                .handle((ChatResponse response, reactor.core.publisher.SynchronousSink<LlmChunk> sink) ->
                    collectChunk(response, sink, toolCalls, positionKeys, latestUsage))
                .doOnComplete(() -> logActualUsage(latestUsage.get(), taskId, modelRequestNumber))
                .concatWith(Mono.<LlmChunk>fromSupplier(() -> LlmChunk.completed(toolCalls.values().stream()
                    .map(ToolCallAccumulator::toToolCall).toList())));
        });
    }

    /** 收集响应块和工具参数；覆盖用量快照，避免累计流式用量被重复相加。 */
    private void collectChunk(ChatResponse response, reactor.core.publisher.SynchronousSink<LlmChunk> sink,
        Map<String, ToolCallAccumulator> toolCalls, Map<Integer, String> positionKeys,
        AtomicReference<Usage> latestUsage) {
        if (response != null && response.getMetadata() != null && response.getMetadata().getUsage() != null
            && hasPositiveTokens(response.getMetadata().getUsage())) {
            latestUsage.set(response.getMetadata().getUsage());
        }
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            return;
        }
        AssistantMessage message = response.getResult().getOutput();
        String text = message.getText();
        if (text != null && !text.isEmpty()) {
            sink.next(LlmChunk.text(text));
        }
        Map<String, Integer> chunkCallCounts = new HashMap<>();
        for (int position = 0; position < message.getToolCalls().size(); position++) {
            AssistantMessage.ToolCall call = message.getToolCalls().get(position);
            String baseKey = resolveToolCallKey(call, position, positionKeys);
            int occurrence = chunkCallCounts.merge(baseKey, 1, Integer::sum) - 1;
            String key = occurrence == 0 ? baseKey : baseKey + "#" + occurrence;
            toolCalls.computeIfAbsent(key, ignored -> new ToolCallAccumulator(call.id(), call.type()))
                .append(call);
        }
    }

    /** 正常流结束后只打印最后一份有效用量；缺失时明确标记，不能把估算值当成供应商计费值。 */
    private void logActualUsage(Usage usage, String taskId, int modelRequestNumber) {
        if (usage == null) {
            HarnessLog.event("MODEL_USAGE", taskId).field("modelRequestNumber", modelRequestNumber)
                .field("usageSource", "UNAVAILABLE").info();
            return;
        }
        HarnessLog.event("MODEL_USAGE", taskId).field("modelRequestNumber", modelRequestNumber)
            .field("usageSource", "PROVIDER").field("promptTokens", usage.getPromptTokens())
            .field("completionTokens", usage.getCompletionTokens()).field("totalTokens", usage.getTotalTokens()).info();
    }

    /** 判断供应商用量对象是否至少包含一个有效 Token 数值。 */
    private boolean hasPositiveTokens(Usage usage) {
        return isPositive(usage.getPromptTokens()) || isPositive(usage.getCompletionTokens())
            || isPositive(usage.getTotalTokens());
    }

    /** 判断 Token 数值是否有效，兼容 Spring AI 返回 null 的情况。 */
    private boolean isPositive(Integer tokens) {
        return tokens != null && tokens > 0;
    }

    /** 为没有稳定 ID 的工具分片按工具位置生成适配层内部关联键。 */
    private String resolveToolCallKey(AssistantMessage.ToolCall call, int position,
        Map<Integer, String> positionKeys) {
        if (call.id() == null || call.id().isBlank()) {
            return positionKeys.computeIfAbsent(position, index -> "index-" + index);
        }
        positionKeys.put(position, call.id());
        return call.id();
    }

    /** 生成本轮供应商请求，并只把模型适配器所需的工具定义转换为框架回调。 */
    private Prompt createPrompt(ChatModel chatModel, LlmRequest request) {
        if (!(chatModel.getOptions() instanceof ToolCallingChatOptions defaultOptions)) {
            throw AgentException.dependencyUnavailable("当前聊天模型不支持工具调用参数");
        }
        List<ToolCallback> callbacks = request.tools().stream().map(this::toToolCallback).toList();
        ToolCallingChatOptions options = createRequestOptions(defaultOptions, callbacks, request.thinkingMode());
        return new Prompt(toSpringMessages(request.messages()), options);
    }

    /** 按请求生成不可共享的模型选项，避免上一轮思考模式污染下一轮请求。 */
    private ToolCallingChatOptions createRequestOptions(ToolCallingChatOptions defaultOptions,
        List<ToolCallback> callbacks, ThinkingMode thinkingMode) {
        if (!(defaultOptions instanceof OpenAiChatOptions openAiOptions)) {
            return defaultOptions.mutate().toolCallbacks(callbacks).build();
        }
        OpenAiChatOptions.Builder builder = openAiOptions.mutate();
        builder.toolCallbacks(callbacks);
        // 1、要求兼容 OpenAI 协议的供应商在流末返回用量；2、没有用量时继续使用本地估算值。
        builder.streamUsage(true);
        builder.extraBody(createThinkingOptions(thinkingMode));
        return builder.build();
    }

    /** 将统一思考模式转换为 Qwen 或 DeepSeek 的兼容协议参数。 */
    private Map<String, Object> createThinkingOptions(ThinkingMode thinkingMode) {
        boolean enabled = thinkingMode == ThinkingMode.DEEP;
        String provider = llmProperties == null ? "qwen" : llmProperties.getProvider();
        if ("deepseek".equals(provider)) {
            return Map.of("thinking", Map.of("type", enabled ? "enabled" : "disabled"));
        }
        if (!enabled) {
            return Map.of("enable_thinking", false);
        }
        int budget = llmProperties == null ? 4096 : llmProperties.getDeepThinkingBudget();
        return Map.of("enable_thinking", true, "thinking_budget", budget);
    }

    /** 将项目工具定义转换成不执行实际动作的 Spring AI 工具描述。 */
    private ToolCallback toToolCallback(ToolDefinition definition) {
        org.springframework.ai.tool.definition.ToolDefinition springDefinition =
            org.springframework.ai.tool.definition.ToolDefinition.builder()
                .name(definition.name()).description(definition.description())
                .inputSchema(definition.inputSchema()).build();
        return new ToolCallback() {
            @Override
            public org.springframework.ai.tool.definition.ToolDefinition getToolDefinition() {
                return springDefinition;
            }

            @Override
            public String call(String arguments) {
                throw new UnsupportedOperationException("模型适配器中的工具描述不能直接执行工具");
            }

            @Override
            public String call(String arguments, org.springframework.ai.chat.model.ToolContext toolContext) {
                throw new UnsupportedOperationException("模型适配器中的工具描述不能直接执行工具");
            }
        };
    }

    /** 把项目消息转换为 Spring AI 消息，供应商差异只在此处处理。 */
    private List<Message> toSpringMessages(List<LlmMessage> messages) {
        return messages.stream().map(this::toSpringMessage).toList();
    }

    /** 转换单条模型消息并保留工具调用与工具结果的关联关系。 */
    private Message toSpringMessage(LlmMessage message) {
        return switch (message.role()) {
            case SYSTEM -> new SystemMessage(message.content());
            case USER -> new UserMessage(message.content());
            case ASSISTANT -> AssistantMessage.builder().content(message.content())
                .toolCalls(message.toolCalls().stream().map(this::toSpringToolCall).toList()).build();
            case TOOL -> ToolResponseMessage.builder().responses(message.toolResults().stream()
                .map(result -> new ToolResponseMessage.ToolResponse(result.toolCallId(), result.toolName(),
                    result.content())).toList()).build();
        };
    }

    /** 把统一工具调用转换成 Spring AI 的助手工具调用。 */
    private AssistantMessage.ToolCall toSpringToolCall(ToolCall call) {
        return new AssistantMessage.ToolCall(call.id(), call.type(), call.name(), call.arguments());
    }

    /** 记录安全的请求元数据，避免适配器日志泄露提示词和工具参数。 */
    private void logModelRequest(String taskId, int modelRequestNumber, LlmRequest request) {
        int estimatedInputTokens = CONTEXT_TOKEN_ESTIMATOR.estimateRequestTokens(request);
        HarnessLog.event("MODEL_REQUEST", taskId).field("modelRequestNumber", modelRequestNumber)
            .field("provider", llmProperties == null ? null : llmProperties.getProvider())
            .field("model", llmProperties == null ? null : llmProperties.getModel())
            .field("thinkingMode", request.thinkingMode()).field("messageCount", request.messages().size())
            .field("toolCount", request.tools().size()).field("estimatedInputTokens", estimatedInputTokens).info();
    }

    /** 计算模型流耗时，避免系统时间调整影响诊断结果。 */
    private long elapsedMillis(long startedNanos) {
        return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
    }

    /** 计算异常发生前模型最后一个分片的空闲时间；没有分片时返回 -1。 */
    private long gapMillis(AtomicLong lastChunkNanos) {
        long lastChunk = lastChunkNanos.get();
        return lastChunk < 0 ? -1 : elapsedMillis(lastChunk);
    }

    /** 获取当前模型；模型未配置时转换为 Agent 统一依赖异常。 */
    private ChatModel getChatModel() {
        ChatModel chatModel = chatModelSupplier.get();
        if (chatModel == null) {
            throw AgentException.dependencyUnavailable("未启用聊天模型，请检查模型配置");
        }
        return chatModel;
    }

    /** 模型工具调用分片聚合器，供应商的分片规则不向核心流程泄露。 */
    private static final class ToolCallAccumulator {

        private final String id;
        private final String type;
        private String name = "";
        private final StringBuilder arguments = new StringBuilder();

        private ToolCallAccumulator(String id, String type) {
            this.id = id;
            this.type = type;
        }

        private void append(AssistantMessage.ToolCall call) {
            if (call.name() != null && !call.name().isBlank()) {
                name = call.name();
            }
            if (call.arguments() != null) {
                arguments.append(call.arguments());
            }
        }

        private ToolCall toToolCall() {
            return new ToolCall(id, type, name, arguments.toString());
        }
    }
}
