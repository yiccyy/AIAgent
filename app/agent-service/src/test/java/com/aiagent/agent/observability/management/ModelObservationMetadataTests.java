package com.aiagent.agent.observability.management;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.aiagent.agent.config.properties.AppProperties.LlmProperties;
import com.aiagent.agent.llm.model.ModelCallScope;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

/** 摘要取实际角色、工具和选项，不把模型别名或秘密作为版本快照。 */
class ModelObservationMetadataTests {
    @Test
    void promptHashIncludesRoleBoundariesToolResultsAndDefinitions() {
        OpenAiChatOptions options = OpenAiChatOptions.builder().model("test-model").build();
        String system = capture(new Prompt(List.of(new SystemMessage("相同文本")), options)).getPromptHash();
        String user = capture(new Prompt(List.of(new UserMessage("相同文本")), options)).getPromptHash();
        assertThat(system).isNotEqualTo(user).matches("[a-f0-9]{64}");
        ToolResponseMessage first = ToolResponseMessage.builder().responses(List.of(
            new ToolResponseMessage.ToolResponse("call-a", "read_status", "结果甲"))).build();
        ToolResponseMessage second = ToolResponseMessage.builder().responses(List.of(
            new ToolResponseMessage.ToolResponse("call-a", "read_status", "结果乙"))).build();
        assertThat(capture(new Prompt(first, options)).getPromptHash())
            .isNotEqualTo(capture(new Prompt(second, options)).getPromptHash());
        options = options.mutate().toolCallbacks(List.of(tool("工具说明甲"))).build();
        String tools = capture(new Prompt(new UserMessage("问题"), options)).getPromptHash();
        options = options.mutate().toolCallbacks(List.of(tool("工具说明乙"))).build();
        assertThat(capture(new Prompt(new UserMessage("问题"), options)).getPromptHash()).isNotEqualTo(tools);
    }

    @Test
    void configurationUsesActualOptionsAndExcludesSecretsAndUrlCredentials() {
        LlmProperties properties = new LlmProperties();
        properties.setApiKey("first-test-secret");
        properties.setBaseUrl("https://first:secret@model.test/v1?apiKey=first");
        OpenAiChatOptions first = OpenAiChatOptions.builder().model("actual-title-model").maxTokens(24)
            .apiKey("option-secret-one").extraBody(Map.of("enable_thinking", false, "apiKey", "hidden-one")).build();
        Prompt prompt = new Prompt(new UserMessage("问题"), first);
        ModelObservationMetadata before = ModelObservationMetadata.capture(prompt, first, properties);
        properties.setApiKey("second-test-secret");
        properties.setBaseUrl("https://second:changed@model.test/v1?apiKey=second");
        OpenAiChatOptions second = first.mutate().apiKey("option-secret-two")
            .extraBody(Map.of("apiKey", "hidden-two", "enable_thinking", false)).build();
        ModelObservationMetadata after = ModelObservationMetadata.capture(new Prompt("问题", second), first, properties);
        assertThat(before.getConfigHash()).isEqualTo(after.getConfigHash());
        assertThat(after.getModel()).isEqualTo("actual-title-model");
        assertThat(ModelObservationMetadata.capture(new Prompt("问题", second.mutate().maxTokens(48).build()),
            first, properties).getConfigHash()).isNotEqualTo(before.getConfigHash());
    }

    @Test
    void onlyExplicitProviderVersionIsAcceptedAndConfirmedResultSurvivesCancellation() {
        ChatResponse alias = new ChatResponse(List.of(), ChatResponseMetadata.builder().model("response-model").build());
        assertThat(ModelObservationMetadata.responseVersion(alias)).isNull();
        ChatResponse version = new ChatResponse(List.of(), ChatResponseMetadata.builder()
            .keyValue("model_version", "provider-version-2026").build());
        ObservedModelCall call = new ObservedModelCall(ModelCallScope.task("task-test"), "configured-alias", null, 1);
        call.start();
        call.response(version);
        assertThat(call.getModelVersion()).isEqualTo("provider-version-2026");
        assertThat(call.acceptTerminal("UNKNOWN")).isTrue();
        assertThat(call.acceptTerminal("SUCCEEDED")).isTrue();
        assertThat(call.acceptTerminal("UNKNOWN")).isFalse();
        assertThat(call.acceptTerminal("FAILED")).isFalse();
    }

    private ModelObservationMetadata capture(Prompt prompt) {
        return ModelObservationMetadata.capture(prompt, null, new LlmProperties());
    }

    private ToolCallback tool(String description) {
        ToolCallback callback = mock(ToolCallback.class);
        when(callback.getToolDefinition()).thenReturn(ToolDefinition.builder().name("read_status")
            .description(description).inputSchema("{\"type\":\"object\"}").build());
        return callback;
    }
}
