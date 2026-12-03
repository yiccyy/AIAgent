package com.aiagent.agent.observability.management;

import com.aiagent.agent.config.properties.AppProperties.LlmProperties;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.Getter;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import tools.jackson.databind.ObjectMapper;

/** 只保留实际请求摘要与无密钥配置摘要，不让框架选项的密钥和请求正文进入观测。 */
@Getter
public final class ModelObservationMetadata {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final String provider;
    private final String model;
    private final String promptHash;
    private final String configHash;

    private ModelObservationMetadata(String provider, String model, String promptHash, String configHash) {
        this.provider = provider;
        this.model = model;
        this.promptHash = promptHash;
        this.configHash = configHash;
    }

    /** 1、选择实际请求选项；2、按消息角色和工具结构取摘要；3、仅哈希白名单配置。 */
    public static ModelObservationMetadata capture(Prompt prompt, ChatOptions defaults, LlmProperties properties) {
        ChatOptions options = prompt.getOptions() == null ? defaults : prompt.getOptions();
        String provider = properties == null ? null : properties.getProvider();
        String model = options == null ? null : options.getModel();
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("messages", prompt.getInstructions().stream().map(ModelObservationMetadata::message).toList());
        request.put("tools", tools(options));
        return new ModelObservationMetadata(provider, model, hash(request), hash(config(options, properties)));
    }

    /** 仅供应商显式版本字段可作为版本，响应模型别名和本地配置名称都不能冒充版本。 */
    public static String responseVersion(ChatResponse response) {
        if (response == null || response.getMetadata() == null) {
            return null;
        }
        for (String key : List.of("model_version", "modelVersion")) {
            Object value = response.getMetadata().get(key);
            if (value instanceof String version && version.matches("[A-Za-z0-9._:/@+\\-]{1,128}")) {
                return version;
            }
        }
        return null;
    }

    /** 保留角色、消息边界及工具协议字段，避免单纯拼接文本导致不同请求产生同一摘要。 */
    private static Map<String, Object> message(Message message) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("role", message.getMessageType().name());
        result.put("text", message.getText());
        if (message instanceof AssistantMessage assistant) {
            result.put("toolCalls", assistant.getToolCalls().stream().map(call -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", call.id());
                item.put("type", call.type());
                item.put("name", call.name());
                item.put("arguments", call.arguments());
                return item;
            }).toList());
        }
        if (message instanceof ToolResponseMessage tool) {
            result.put("toolResults", tool.getResponses().stream().map(response -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", response.id());
                item.put("name", response.name());
                item.put("data", response.responseData());
                return item;
            }).toList());
        }
        return result;
    }

    /** 工具名称、说明和结构来自本次请求回调，不读取回调内部对象或执行闭包。 */
    private static List<Map<String, Object>> tools(ChatOptions options) {
        if (!(options instanceof ToolCallingChatOptions toolOptions) || toolOptions.getToolCallbacks() == null) {
            return List.of();
        }
        return toolOptions.getToolCallbacks().stream().map(callback -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", callback.getToolDefinition().name());
            item.put("description", callback.getToolDefinition().description());
            item.put("schema", callback.getToolDefinition().inputSchema());
            return item;
        }).toList();
    }

    /** 白名单不会读取 apiKey、credential、headers、用户标识或任意 extraBody 字段。 */
    private static Map<String, Object> config(ChatOptions options, LlmProperties properties) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("provider", properties == null ? null : properties.getProvider());
        String endpoint = properties == null ? null : properties.getBaseUrl();
        if (options != null) {
            result.put("model", options.getModel());
            result.put("maxTokens", options.getMaxTokens());
            result.put("temperature", options.getTemperature());
            result.put("topP", options.getTopP());
            result.put("topK", options.getTopK());
            result.put("frequencyPenalty", options.getFrequencyPenalty());
            result.put("presencePenalty", options.getPresencePenalty());
            result.put("stop", options.getStopSequences());
        }
        if (options instanceof OpenAiChatOptions openAi) {
            openAiConfig(result, openAi);
            endpoint = openAi.getBaseUrl() == null ? endpoint : openAi.getBaseUrl();
        }
        result.put("endpoint", endpoint(endpoint));
        return result;
    }

    /** 供应商扩展只接收已知数值与思考开关，防止未来额外字段无意携带秘密。 */
    private static void openAiConfig(Map<String, Object> result, OpenAiChatOptions options) {
        result.put("maxCompletionTokens", options.getMaxCompletionTokens());
        result.put("seed", options.getSeed());
        result.put("n", options.getN());
        result.put("parallelToolCalls", options.getParallelToolCalls());
        result.put("reasoningEffort", options.getReasoningEffort());
        result.put("outputSchema", options.getOutputSchema());
        Map<String, Object> extra = options.getExtraBody();
        if (extra != null) {
            Object enabled = extra.get("enable_thinking");
            Object budget = extra.get("thinking_budget");
            if (enabled instanceof Boolean) {
                result.put("enableThinking", enabled);
            }
            if (budget instanceof Number) {
                result.put("thinkingBudget", budget);
            }
            Object thinking = extra.get("thinking");
            if (thinking instanceof Map<?, ?> map && map.get("type") instanceof String type
                && List.of("enabled", "disabled").contains(type)) {
                result.put("thinking", type);
            }
        }
    }

    /** 地址只保留协议、主机、端口与路径，用户信息、查询参数和片段不进入配置摘要。 */
    private static String endpoint(String value) {
        if (value == null) {
            return null;
        }
        try {
            URI uri = URI.create(value);
            return new URI(uri.getScheme(), null, uri.getHost(), uri.getPort(), uri.getPath(), null, null).toString();
        } catch (IllegalArgumentException | java.net.URISyntaxException exception) {
            return null;
        }
    }

    /** JSON 明确表示空值、列表与字符串边界；序列化正文仅存在于当前栈，不保存或打印。 */
    private static String hash(Object value) {
        return ObservationCrypto.hash(JSON.writeValueAsString(value));
    }
}
