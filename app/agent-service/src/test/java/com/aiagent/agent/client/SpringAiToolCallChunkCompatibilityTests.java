package com.aiagent.agent.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.openai.core.JsonField;
import com.openai.core.JsonValue;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionChunk;
import com.openai.models.chat.completions.ChatCompletionChunk.Choice;
import com.openai.models.chat.completions.ChatCompletionChunk.Choice.Delta;
import com.openai.models.chat.completions.ChatCompletionChunk.Choice.Delta.ToolCall;
import com.openai.models.chat.completions.ChatCompletionChunk.Choice.Delta.ToolCall.Function;
import java.lang.reflect.Method;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 验证归一化片段能够通过 Spring AI 2.0.0 的工具调用合并流程。
 */
class SpringAiToolCallChunkCompatibilityTests {

    @Test
    void shouldMergeNormalizedContinuationIntoCompleteToolCall() throws ReflectiveOperationException {
        // 1. 构造工具调用首片段；2. 构造已移除重复 id 的参数续传片段；
        // 3. 调用当前 Spring AI 合并器验证工具名和参数完整。
        ChatCompletionChunk firstChunk = toolChunk(firstToolCall());
        ChatCompletionChunk continuedChunk = toolChunk(continuedToolCall());
        ChatCompletion completion = mergeAndConvert(List.of(firstChunk, continuedChunk, finishChunk()));

        var toolCall = completion.choices().get(0).message().toolCalls().orElseThrow().get(0).asFunction();
        assertThat(toolCall.id()).isEqualTo("call-1");
        assertThat(toolCall.function().name()).isEqualTo("service_status");
        assertThat(toolCall.function().arguments()).isEqualTo("{\"service\":\"agent-service\"}");
    }

    /**
     * 执行步骤：1. 反射调用依赖内部片段合并器；2. 将合并片段转换为完整响应。
     */
    private ChatCompletion mergeAndConvert(List<ChatCompletionChunk> chunks) throws ReflectiveOperationException {
        Class<?> mergerClass = Class.forName("org.springframework.ai.openai.OpenAiChatModel$ChunkMerger");
        Method mergeMethod = mergerClass.getDeclaredMethod("mergeChunks", List.class);
        Method convertMethod = mergerClass.getDeclaredMethod("chunkToChatCompletion", ChatCompletionChunk.class);
        mergeMethod.setAccessible(true);
        convertMethod.setAccessible(true);
        ChatCompletionChunk mergedChunk = (ChatCompletionChunk) mergeMethod.invoke(null, chunks);
        return (ChatCompletion) convertMethod.invoke(null, mergedChunk);
    }

    /**
     * 构造步骤：1. 包装指定工具片段；2. 填充 OpenAI 流式响应必填字段。
     */
    private ChatCompletionChunk toolChunk(ToolCall toolCall) {
        Delta delta = Delta.builder().toolCalls(List.of(toolCall)).build();
        Choice choice = Choice.builder().index(0).delta(delta)
            .finishReason(JsonField.ofNullable(null)).build();
        return baseChunk(choice);
    }

    /**
     * 构造步骤：1. 创建工具调用结束原因；2. 使用空增量结束当前工具流。
     */
    private ChatCompletionChunk finishChunk() {
        Choice choice = Choice.builder().index(0).delta(Delta.builder().build())
            .finishReason(Choice.FinishReason.TOOL_CALLS).build();
        return baseChunk(choice);
    }

    /**
     * 构造步骤：1. 设置固定响应元数据；2. 添加当前候选片段。
     */
    private ChatCompletionChunk baseChunk(Choice choice) {
        return ChatCompletionChunk.builder().id("chatcmpl-1").created(1).model("qwen")
            .object_(JsonValue.from("chat.completion.chunk")).choices(List.of(choice)).build();
    }

    /**
     * 构造步骤：1. 创建工具名；2. 写入参数首段和真实调用标识。
     */
    private ToolCall firstToolCall() {
        Function function = Function.builder().name("service_status").arguments("{\"service\":").build();
        return ToolCall.builder().index(0).id("call-1").function(function).build();
    }

    /**
     * 构造步骤：1. 创建参数续传内容；2. 不携带重复 id 和工具名。
     */
    private ToolCall continuedToolCall() {
        Function function = Function.builder().arguments("\"agent-service\"}").build();
        return ToolCall.builder().index(0).function(function).build();
    }
}
