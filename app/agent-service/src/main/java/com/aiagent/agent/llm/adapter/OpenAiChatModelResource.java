package com.aiagent.agent.llm.adapter;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.client.OpenAiToolCallStreamInterceptor;
import com.aiagent.agent.config.properties.AppProperties.LlmProperties;
import com.openai.client.OpenAIClient;
import com.openai.client.OpenAIClientAsync;
import com.openai.client.OpenAIClientAsyncImpl;
import com.openai.client.OpenAIClientImpl;
import com.openai.core.ClientOptions;
import java.util.Map;
import java.util.Objects;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.http.okhttp.SpringAiOpenAiHttpClient;

/** OpenAI 兼容模型资源，统一承载 Qwen 和 DeepSeek 的客户端创建及释放。 */
final class OpenAiChatModelResource implements AutoCloseable {

    private final OpenAIClient openAiClient;
    private final OpenAIClientAsync openAiClientAsync;
    private final OpenAiChatModel chatModel;

    /** 根据统一配置创建客户端，并把供应商流式协议归一化接入真实 HTTP 链路。 */
    OpenAiChatModelResource(LlmProperties properties,
        OpenAiToolCallStreamInterceptor streamInterceptor) {
        this(properties, properties == null ? null : properties.getModel(),
            properties != null && properties.isThinkingEnabled(), streamInterceptor);
    }

    /**
     * 使用共享连接创建指定模型资源。
     *
     * <p>执行步骤：1、复用主模型供应商连接；2、独立选择模型；
     * 3、按任务类型决定是否开启思考。</p>
     */
    OpenAiChatModelResource(LlmProperties properties, String model, boolean thinkingEnabled,
        OpenAiToolCallStreamInterceptor streamInterceptor) {
        validate(properties, model);
        this.openAiClient = new OpenAIClientImpl(createClientOptions(properties, streamInterceptor));
        this.openAiClientAsync = new OpenAIClientAsyncImpl(createClientOptions(properties, streamInterceptor));
        this.chatModel = OpenAiChatModel.builder()
            .openAiClient(openAiClient)
            .openAiClientAsync(openAiClientAsync)
            .options(createChatOptions(properties, model, thinkingEnabled))
            .build();
    }

    /** 返回 Spring AI 模型，仅供模型适配边界使用。 */
    ChatModel chatModel() {
        return chatModel;
    }

    /** 关闭同步和异步客户端，释放连接池和后台线程。 */
    @Override
    public void close() {
        openAiClient.close();
        openAiClientAsync.close();
    }

    /** 校验当前选中提供方所需的通用连接参数。 */
    private void validate(LlmProperties properties, String model) {
        if (properties == null || isBlank(properties.getApiKey())) {
            throw AgentException.dependencyUnavailable(
                "模型 API Key 未配置，请检查配置中心或环境变量");
        }
        if (isBlank(properties.getBaseUrl()) || isBlank(model)) {
            throw AgentException.dependencyUnavailable("模型地址或模型名称未配置");
        }
    }

    /** 构造 OpenAI Java 客户端配置，Qwen 和 DeepSeek 都使用兼容协议。 */
    private ClientOptions createClientOptions(LlmProperties properties,
        OpenAiToolCallStreamInterceptor streamInterceptor) {
        return ClientOptions.builder()
            // 该客户端由项目手工创建，必须显式挂载拦截器；
            // Spring Boot 自动定制器不会自动作用于此客户端。
            .httpClient(SpringAiOpenAiHttpClient.builder().interceptor(streamInterceptor).build())
            .baseUrl(properties.getBaseUrl())
            .apiKey(properties.getApiKey())
            .build();
    }

    /** 按提供方生成思考模式参数，避免把 Qwen 参数直接套用到 DeepSeek。 */
    private OpenAiChatOptions createChatOptions(LlmProperties properties, String model, boolean thinkingEnabled) {
        Map<String, Object> thinkingOptions = "deepseek".equals(properties.getProvider())
            ? Map.of("thinking", Map.of("type", thinkingEnabled ? "enabled" : "disabled"))
            : Map.of("enable_thinking", thinkingEnabled);
        return OpenAiChatOptions.builder().model(model).extraBody(thinkingOptions).build();
    }

    /** 统一处理空值和空白值，避免客户端构造阶段出现供应商无关的异常。 */
    private boolean isBlank(String value) {
        return Objects.isNull(value) || value.isBlank();
    }
}
