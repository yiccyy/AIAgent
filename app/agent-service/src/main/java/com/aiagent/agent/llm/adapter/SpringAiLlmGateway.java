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
import com.aiagent.agent.llm.model.ModelCallScope;
import com.aiagent.agent.observability.management.ObservedModelCall;
import com.aiagent.agent.observability.management.ModelObservationMetadata;
import com.aiagent.agent.observability.management.RuntimeObservationRecorder;
import com.aiagent.agent.task.entity.ModelCallUsageEntity;
import com.aiagent.agent.task.service.ModelUsagePersistenceService;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolDefinition;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.time.Instant;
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
    private final ModelUsagePersistenceService modelUsagePersistenceService;
    private RuntimeObservationRecorder runtimeObservation;

    /** 可选观测装配与供应商客户端解耦，关闭功能时不改变既有模型接口行为。 */
    @Autowired(required = false)
    public void setRuntimeObservation(RuntimeObservationRecorder observation) {
        runtimeObservation = observation;
    }

    /** 使用统一 app.llm 配置创建当前模型，作为现有百炼模型的适配入口。 */
    @Autowired
    public SpringAiLlmGateway(LlmProperties properties,
        ModelExecutionScheduler modelExecutionScheduler, ModelExecutionProperties modelExecutionProperties,
        OpenAiToolCallStreamInterceptor streamInterceptor,
        ModelUsagePersistenceService modelUsagePersistenceService) {
        this(new OpenAiChatModelResource(properties, streamInterceptor), modelExecutionScheduler,
            modelExecutionProperties, properties, modelUsagePersistenceService);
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
            llmProperties, null);
    }

    /** 使用指定模型资源并记录生产模型用量。 */
    SpringAiLlmGateway(OpenAiChatModelResource modelResource,
        ModelExecutionScheduler modelExecutionScheduler, ModelExecutionProperties modelExecutionProperties,
        LlmProperties llmProperties, ModelUsagePersistenceService modelUsagePersistenceService) {
        this(modelResource::chatModel, modelResource, modelExecutionScheduler, modelExecutionProperties,
            llmProperties, modelUsagePersistenceService);
    }

    /** 使用测试模型供应函数，验证适配逻辑时不创建真实供应商客户端。 */
    SpringAiLlmGateway(Supplier<ChatModel> chatModelSupplier,
        ModelExecutionScheduler modelExecutionScheduler, ModelExecutionProperties modelExecutionProperties) {
        this(chatModelSupplier, null, modelExecutionScheduler, modelExecutionProperties, null);
    }

    /** 使用指定模型供应函数和提供方配置，验证配置驱动的思考参数转换。 */
    SpringAiLlmGateway(Supplier<ChatModel> chatModelSupplier,
        ModelExecutionScheduler modelExecutionScheduler, ModelExecutionProperties modelExecutionProperties,
        LlmProperties llmProperties) {
        this(chatModelSupplier, null, modelExecutionScheduler, modelExecutionProperties, llmProperties);
    }

    /** 测试模型供应函数和用量存储协作，不创建真实供应商客户端。 */
    SpringAiLlmGateway(Supplier<ChatModel> chatModelSupplier,
        ModelExecutionScheduler modelExecutionScheduler, ModelExecutionProperties modelExecutionProperties,
        ModelUsagePersistenceService modelUsagePersistenceService) {
        this(chatModelSupplier, null, modelExecutionScheduler, modelExecutionProperties,
            null, modelUsagePersistenceService);
    }

    /** 初始化模型调用依赖和资源生命周期。 */
    private SpringAiLlmGateway(Supplier<ChatModel> chatModelSupplier, AutoCloseable modelResource,
        ModelExecutionScheduler modelExecutionScheduler, ModelExecutionProperties modelExecutionProperties,
        LlmProperties llmProperties) {
        this(chatModelSupplier, modelResource, modelExecutionScheduler, modelExecutionProperties,
            llmProperties, null);
    }

    /** 初始化模型调用依赖、资源生命周期和观测持久化。 */
    private SpringAiLlmGateway(Supplier<ChatModel> chatModelSupplier, AutoCloseable modelResource,
        ModelExecutionScheduler modelExecutionScheduler, ModelExecutionProperties modelExecutionProperties,
        LlmProperties llmProperties, ModelUsagePersistenceService modelUsagePersistenceService) {
        this.chatModelSupplier = chatModelSupplier;
        this.modelResource = modelResource;
        this.modelExecutionScheduler = modelExecutionScheduler;
        this.modelExecutionProperties = modelExecutionProperties;
        this.llmProperties = llmProperties;
        this.modelUsagePersistenceService = modelUsagePersistenceService;
    }

    /** 流式调用步骤：1、构造供应商请求；2、归一化响应块；
     * 3、补充完整工具调用结束事件；模型供应商差异全部在适配器内收敛。 */
    @Override
    public Flux<LlmChunk> stream(String taskId, int modelRequestNumber, LlmRequest request) {
        ChatModel chatModel = getChatModel();
        ToolNameMapping names = new ToolNameMapping(request);
        Prompt prompt = createPrompt(chatModel, names.toModelRequest(request));
        ObservedModelCall call = observationCall(ModelCallScope.task(taskId), chatModel, prompt, modelRequestNumber);
        logModelRequest(taskId, modelRequestNumber, request);
        long startedNanos = System.nanoTime();
        Instant startedAt = Instant.now();
        AtomicBoolean firstTextLogged = new AtomicBoolean();
        AtomicLong firstTextDurationMs = new AtomicLong(-1);
        AtomicInteger chunkCount = new AtomicInteger();
        AtomicLong lastChunkNanos = new AtomicLong(-1);
        AtomicReference<Usage> latestUsage = new AtomicReference<>();
        return Flux.defer(() -> {
                if (runtimeObservation != null) {
                    runtimeObservation.startMain(call);
                }
                return streamAndNormalize(chatModel, prompt, taskId, modelRequestNumber,
                    startedAt, startedNanos, firstTextDurationMs, latestUsage, call);
            }).map(names::toHarnessChunk).timeout(modelExecutionProperties.getStreamTimeout())
            .onErrorMap(TimeoutException.class,
                exception -> AgentException.dependencyUnavailable("模型响应超时，请稍后重试", exception))
            .onErrorResume(exception -> saveFailedModelCall(taskId, modelRequestNumber,
                startedAt, startedNanos, firstTextDurationMs.get(), latestUsage.get(), call, exception))
            .doOnNext(chunk -> {
                chunkCount.incrementAndGet();
                lastChunkNanos.set(System.nanoTime());
                if (chunk.text() != null && !chunk.text().isEmpty()
                    && firstTextLogged.compareAndSet(false, true)) {
                    firstTextDurationMs.set(elapsedMillis(startedNanos));
                    HarnessLog.event("MODEL_FIRST_TEXT", taskId).field("modelRequestNumber", modelRequestNumber)
                        .field("durationMs", elapsedMillis(startedNanos)).info();
                }
            }).doOnError(exception -> HarnessLog.event("MODEL_STREAM_FAILED", taskId)
                .field("modelRequestNumber", modelRequestNumber).field("durationMs", elapsedMillis(startedNanos))
                .field("chunkCount", chunkCount.get()).field("lastChunkGapMs", gapMillis(lastChunkNanos))
                .field("exceptionType", exception.getClass().getSimpleName()).error())
            .doFinally(signal -> finishStream(call, signal, taskId, modelRequestNumber, startedNanos, chunkCount.get()))
            .subscribeOn(modelExecutionScheduler.scheduler());
    }

    /** 取消只收口已发起调用，已确认结果不会被取消信号降级成 UNKNOWN。 */
    private void finishStream(ObservedModelCall call, reactor.core.publisher.SignalType signal,
        String taskId, int round, long startedNanos, int chunks) {
        if (signal == reactor.core.publisher.SignalType.CANCEL && runtimeObservation != null) {
            runtimeObservation.cancel(call);
        }
        if (signal != reactor.core.publisher.SignalType.ON_ERROR) {
            HarnessLog.event("MODEL_STREAM_FINISHED", taskId).field("modelRequestNumber", round)
                .field("signal", signal).field("durationMs", elapsedMillis(startedNanos))
                .field("chunkCount", chunks).info();
        }
    }

    /** 在线程池中调用摘要模型，保持摘要调用和 Agent 模型调用使用同一适配边界。 */
    @Override
    public Mono<String> generateSummaryReactive(List<LlmMessage> messages) {
        return Mono.fromCallable(() -> generateSummary(messages));
    }

    /** 同步生成摘要，供同步任务上下文构建流程调用。 */
    @Override
    public String generateSummary(List<LlmMessage> messages) {
        return modelExecutionScheduler.submitAndWait(() -> readTextResponse(
            getChatModel().call(new Prompt(toSpringMessages(messages))), "模型没有返回会话摘要"),
            modelExecutionProperties.getRequestTimeout());
    }

    /** 辅助调用在供应商响应边界读取用量，正文只计算摘要哈希，不写入观测。 */
    @Override
    public String generateSummary(List<LlmMessage> messages, ModelCallScope scope) {
        if (runtimeObservation == null || scope == null) {
            return generateSummary(messages);
        }
        return modelExecutionScheduler.submitAndWait(() -> {
            ChatModel model = getChatModel();
            Prompt prompt = new Prompt(toSpringMessages(messages), model.getOptions());
            ObservedModelCall call = observationCall(scope, model, prompt, null);
            ChatResponse response = runtimeObservation.invoke(call, () -> model.call(prompt));
            return readTextResponse(response, "模型没有返回会话摘要");
        }, modelExecutionProperties.getRequestTimeout());
    }

    @Override
    public Mono<String> generateSummaryReactive(List<LlmMessage> messages, ModelCallScope scope) {
        if (runtimeObservation == null || scope == null) {
            return generateSummaryReactive(messages);
        }
        return Mono.defer(() -> {
            ChatModel model = getChatModel();
            Prompt prompt = new Prompt(toSpringMessages(messages), model.getOptions());
            ObservedModelCall call = observationCall(scope, model, prompt, null);
            return modelExecutionScheduler.submitReactive(() -> readTextResponse(runtimeObservation.invoke(call,
                () -> model.call(prompt)), "模型没有返回会话摘要"))
                .timeout(modelExecutionProperties.getRequestTimeout()).doFinally(signal -> {
                    if (signal == reactor.core.publisher.SignalType.CANCEL) {
                        runtimeObservation.cancel(call);
                    }
                });
        });
    }

    /** 请求已完成框架转换后再取摘要，包含实际角色、工具结构和本轮选项。 */
    private ObservedModelCall observationCall(ModelCallScope scope, ChatModel model, Prompt prompt, Integer round) {
        return runtimeObservation == null ? null : new ObservedModelCall(scope,
            ModelObservationMetadata.capture(prompt, model.getOptions(), llmProperties), round);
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
        int modelRequestNumber, Instant startedAt, long startedNanos, AtomicLong firstTextDurationMs,
        AtomicReference<Usage> latestUsage, ObservedModelCall call) {
        return Flux.<LlmChunk>defer(() -> {
            Map<String, ToolCallAccumulator> toolCalls = new LinkedHashMap<>();
            Map<Integer, String> positionKeys = new HashMap<>();
            return chatModel.stream(prompt)
                .doOnNext(response -> {
                    if (call != null) {
                        call.response(response);
                    }
                })
                .handle((ChatResponse response, reactor.core.publisher.SynchronousSink<LlmChunk> sink) ->
                    collectChunk(response, sink, toolCalls, positionKeys, latestUsage))
                .concatWith(Mono.defer(() -> completeModelCall(taskId, modelRequestNumber,
                    latestUsage.get(), startedAt, startedNanos, firstTextDurationMs.get(), toolCalls, call)));
        });
    }

    /** 1、记录供应商用量；2、持久化本轮耗时；3、最后发出完整工具调用结束块。 */
    private Mono<LlmChunk> completeModelCall(String taskId, int modelRequestNumber, Usage usage,
        Instant startedAt, long startedNanos, long firstTextDurationMs,
        Map<String, ToolCallAccumulator> toolCalls, ObservedModelCall call) {
        ModelCallUsageEntity entity = createUsageEntity(taskId, modelRequestNumber, usage,
            startedAt, startedNanos, firstTextDurationMs);
        logActualUsage(usage, taskId, modelRequestNumber);
        if (runtimeObservation != null) {
            runtimeObservation.finishMain(call, entity);
        }
        return saveUsageWithoutBreakingTask(entity).thenReturn(LlmChunk.completed(toolCalls.values().stream()
            .map(ToolCallAccumulator::toToolCall).toList()));
    }

    /** 用供应商最终累计快照构造观测记录；缺失用量时保持 Token 为空。 */
    private ModelCallUsageEntity createUsageEntity(String taskId, int modelRequestNumber, Usage usage,
        Instant startedAt, long startedNanos, long firstTextDurationMs) {
        Instant completedAt = Instant.now();
        ModelCallUsageEntity entity = new ModelCallUsageEntity();
        entity.setTaskId(taskId);
        entity.setModelRequestNumber(modelRequestNumber);
        entity.setUsageSource(usage == null ? "UNAVAILABLE" : "PROVIDER");
        entity.setPromptTokens(usage == null ? null : usage.getPromptTokens());
        entity.setCompletionTokens(usage == null ? null : usage.getCompletionTokens());
        entity.setTotalTokens(usage == null ? null : usage.getTotalTokens());
        entity.setFirstTokenDurationMs(firstTextDurationMs < 0 ? null : firstTextDurationMs);
        entity.setDurationMs(elapsedMillis(startedNanos));
        entity.setStatus("SUCCEEDED");
        entity.setStartedAt(startedAt);
        entity.setCompletedAt(completedAt);
        entity.setUpdatedAt(completedAt);
        return entity;
    }

    /** 失败调用同样持久化，确保额度、超时等问题
     * 不会在报告中被误认为没有调用模型。 */
    private Flux<LlmChunk> saveFailedModelCall(String taskId, int modelRequestNumber,
        Instant startedAt, long startedNanos, long firstTextDurationMs, Usage usage,
        ObservedModelCall call, Throwable exception) {
        ModelCallUsageEntity entity = createUsageEntity(taskId, modelRequestNumber, usage,
            startedAt, startedNanos, firstTextDurationMs);
        entity.setStatus("FAILED");
        entity.setErrorType(rootExceptionType(exception));
        if (runtimeObservation != null) {
            runtimeObservation.finishMain(call, entity);
        }
        return saveUsageWithoutBreakingTask(entity).thenMany(Flux.error(exception));
    }

    /** 展开异步包装异常，报告实际供应商错误类型而不是 CompletionException。 */
    private String rootExceptionType(Throwable exception) {
        Throwable current = exception;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current.getClass().getSimpleName();
    }

    /** 观测写入失败只标记缺口，不允许影响用户已经成功完成的模型调用。 */
    private Mono<Void> saveUsageWithoutBreakingTask(ModelCallUsageEntity entity) {
        if (modelUsagePersistenceService == null) {
            return Mono.empty();
        }
        return modelUsagePersistenceService.saveReactive(entity).onErrorResume(exception -> {
            HarnessLog.event("MODEL_USAGE_PERSIST_FAILED", entity.getTaskId())
                .field("modelRequestNumber", entity.getModelRequestNumber())
                .field("exceptionType", exception.getClass().getSimpleName()).error();
            return Mono.empty();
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

    /** 正常流结束后只打印最后一份有效用量；缺失时明确标记，
     * 不能把估算值当成供应商计费值。 */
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

    /** 统一校验同步模型响应，避免摘要流程接受空结果。 */
    private String readTextResponse(ChatResponse response, String emptyMessage) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            throw AgentException.dependencyUnavailable(emptyMessage);
        }
        String content = response.getResult().getOutput().getText();
        if (content == null || content.isBlank()) {
            throw AgentException.dependencyUnavailable(emptyMessage);
        }
        return content.trim();
    }

    /** 按请求生成不可共享的模型选项，避免上一轮思考模式污染下一轮请求。 */
    private ToolCallingChatOptions createRequestOptions(ToolCallingChatOptions defaultOptions,
        List<ToolCallback> callbacks, ThinkingMode thinkingMode) {
        if (!(defaultOptions instanceof OpenAiChatOptions openAiOptions)) {
            return defaultOptions.mutate().toolCallbacks(callbacks).build();
        }
        OpenAiChatOptions.Builder builder = openAiOptions.mutate();
        builder.toolCallbacks(callbacks);
        // 1、要求兼容 OpenAI 协议的供应商在流末返回用量；
        // 2、没有用量时继续使用本地估算值。
        builder.streamUsage(true);
        builder.extraBody(createThinkingOptions(thinkingMode));
        return builder.build();
    }

    /** 将统一思考模式转换为 Qwen 或 DeepSeek 的兼容协议参数。
     * 1、深度模式始终开启思考；2、如果配置显式开启思考，快速模式也保持开启；
     * 3、这样可以兼容只支持思考模式的 Qwen 推理模型，同时保留普通模型的快速模式。
     */
    private Map<String, Object> createThinkingOptions(ThinkingMode thinkingMode) {
        boolean enabled = thinkingMode == ThinkingMode.DEEP
            || (llmProperties != null && llmProperties.isThinkingEnabled());
        String provider = llmProperties == null ? "qwen" : llmProperties.getProvider();
        if ("deepseek".equals(provider)) {
            return Map.of("thinking", Map.of("type", enabled ? "enabled" : "disabled"));
        }
        if (!enabled) {
            return Map.of("enable_thinking", false);
        }
        if (thinkingMode != ThinkingMode.DEEP) {
            return Map.of("enable_thinking", true);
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
        LlmRequest history = new LlmRequest(messages, List.of());
        return new ToolNameMapping(history).toModelRequest(history).messages().stream()
            .map(this::toSpringMessage).toList();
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
