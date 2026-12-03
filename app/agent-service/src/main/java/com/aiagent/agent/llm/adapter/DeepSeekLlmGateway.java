package com.aiagent.agent.llm.adapter;

import com.aiagent.agent.client.OpenAiToolCallStreamInterceptor;
import com.aiagent.agent.config.model.ModelExecutionScheduler;
import com.aiagent.agent.config.properties.AppProperties.LlmProperties;
import com.aiagent.agent.llm.Llm;
import com.aiagent.agent.llm.model.LlmChunk;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;
import com.aiagent.agent.llm.model.ModelCallScope;
import com.aiagent.agent.observability.management.RuntimeObservationRecorder;
import com.aiagent.agent.task.service.ModelUsagePersistenceService;
import jakarta.annotation.PreDestroy;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

/** DeepSeek 模型提供方适配器，通过 OpenAI 兼容协议接入统一模型边界。 */
@Component
@ConditionalOnProperty(prefix = "app.llm", name = "provider", havingValue = "deepseek")
public class DeepSeekLlmGateway implements Llm {

    private final OpenAiChatModelResource modelResource;
    private final SpringAiLlmGateway delegate;

    /** 手动创建的公共适配器同步接入可选观测组件，避免不同提供方覆盖不一致。 */
    @Autowired(required = false)
    public void setRuntimeObservation(RuntimeObservationRecorder observation) {
        delegate.setRuntimeObservation(observation);
    }

    /** 使用统一 app.llm 配置创建 DeepSeek 客户端，并交给公共适配器处理消息和工具调用。 */
    @Autowired
    public DeepSeekLlmGateway(LlmProperties properties, ModelExecutionScheduler modelExecutionScheduler,
        com.aiagent.agent.config.properties.AppProperties.ModelExecutionProperties modelExecutionProperties,
        OpenAiToolCallStreamInterceptor streamInterceptor,
        ModelUsagePersistenceService modelUsagePersistenceService) {
        this.modelResource = new OpenAiChatModelResource(properties, streamInterceptor);
        this.delegate = new SpringAiLlmGateway(modelResource, modelExecutionScheduler, modelExecutionProperties,
            properties, modelUsagePersistenceService);
    }

    /** 保留旧构造入口供单元测试使用，生产入口统一复用 Spring 管理的流式拦截器。 */
    DeepSeekLlmGateway(LlmProperties properties, ModelExecutionScheduler modelExecutionScheduler,
        com.aiagent.agent.config.properties.AppProperties.ModelExecutionProperties modelExecutionProperties) {
        this(properties, modelExecutionScheduler, modelExecutionProperties,
            new OpenAiToolCallStreamInterceptor(new ObjectMapper()), null);
    }

    /** 转发统一模型接口，核心流程不感知 DeepSeek。 */
    @Override
    public Flux<LlmChunk> stream(String taskId, int modelRequestNumber, LlmRequest request) {
        return delegate.stream(taskId, modelRequestNumber, request);
    }

    /** 转发摘要调用，保持摘要和 Agent 主模型使用同一提供方。 */
    @Override
    public Mono<String> generateSummaryReactive(List<LlmMessage> messages) {
        return delegate.generateSummaryReactive(messages);
    }

    /** 转发同步摘要调用，供会话上下文构建流程使用。 */
    @Override
    public String generateSummary(List<LlmMessage> messages) {
        return delegate.generateSummary(messages);
    }

    @Override
    public String generateSummary(List<LlmMessage> messages, ModelCallScope scope) {
        return delegate.generateSummary(messages, scope);
    }

    @Override
    public Mono<String> generateSummaryReactive(List<LlmMessage> messages, ModelCallScope scope) {
        return delegate.generateSummaryReactive(messages, scope);
    }

    /** 检查 DeepSeek 客户端已经按配置创建。 */
    @Override
    public void checkConfigured() {
        delegate.checkConfigured();
    }

    /** 释放 DeepSeek 同步和异步客户端持有的 HTTP 资源。 */
    @PreDestroy
    public void close() {
        modelResource.close();
    }
}
