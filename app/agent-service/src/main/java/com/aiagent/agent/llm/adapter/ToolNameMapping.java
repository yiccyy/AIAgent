package com.aiagent.agent.llm.adapter;

import com.aiagent.agent.llm.model.LlmChunk;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;
import com.aiagent.agent.observability.management.ObservationCrypto;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolDefinition;
import com.aiagent.agent.tool.model.ToolResult;
import java.util.LinkedHashMap;
import java.util.Map;

/** 只在模型边界转换名称，Harness、权限与持久化继续使用原始工具名称。 */
final class ToolNameMapping {
    private final Map<String, String> outgoing = new LinkedHashMap<>();
    private final Map<String, String> incoming = new LinkedHashMap<>();

    /** 收集当前定义和历史调用，历史工具即使本轮不可用也必须使用一致的名称。 */
    ToolNameMapping(LlmRequest request) {
        request.tools().forEach(tool -> add(tool.name()));
        request.messages().forEach(message -> {
            message.toolCalls().forEach(call -> add(call.name()));
            message.toolResults().forEach(result -> add(result.toolName()));
        });
    }

    /** 稳定摘要避免简单替换点号造成名称冲突，名称长度始终不超过64字符。 */
    private void add(String name) {
        String alias = name.matches("[A-Za-z0-9_-]{1,64}") ? name
            : "t_" + ObservationCrypto.hash(name).substring(0, 60);
        String previous = incoming.putIfAbsent(alias, name);
        if (previous != null && !previous.equals(name)) {
            throw new IllegalArgumentException("模型工具名称映射冲突，拒绝发送有歧义的工具定义");
        }
        outgoing.put(name, alias);
    }

    /** 1、转换工具定义；2、转换历史调用与结果；3、保留调用标识、内容和原始请求不变。 */
    LlmRequest toModelRequest(LlmRequest request) {
        return new LlmRequest(request.messages().stream().map(this::message).toList(),
            request.tools().stream().map(tool -> new ToolDefinition(outgoing.get(tool.name()),
                tool.description(), tool.inputSchema())).toList(), request.thinkingMode());
    }

    /** 仅完成块包含完整工具名称，归并分片之后再还原，不能逐片猜测别名。 */
    LlmChunk toHarnessChunk(LlmChunk chunk) {
        if (!chunk.completed()) {
            return chunk;
        }
        return LlmChunk.completed(chunk.toolCalls().stream().map(call -> new ToolCall(call.id(), call.type(),
            incoming.getOrDefault(call.name(), call.name()), call.arguments())).toList());
    }

    /** 历史助手调用和工具结果必须成对转换，快照引用与参数正文保持原值。 */
    private LlmMessage message(LlmMessage message) {
        return switch (message.role()) {
            case SYSTEM, USER -> message;
            case ASSISTANT -> LlmMessage.assistant(message.content(), message.toolCalls().stream()
                .map(call -> new ToolCall(call.id(), call.type(), outgoing.get(call.name()), call.arguments()))
                .toList());
            case TOOL -> LlmMessage.tool(message.toolResults().stream().map(result -> new ToolResult(
                result.toolCallId(), outgoing.get(result.toolName()), result.content(), result.snapshotKey()))
                .toList());
        };
    }
}
