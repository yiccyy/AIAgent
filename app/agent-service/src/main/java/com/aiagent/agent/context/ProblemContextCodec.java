package com.aiagent.agent.context;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.conversation.service.ToolSummaryCodec;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolResult;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 只保存可复用历史，不把当前系统提示词、时间和任务限制带到下次任务。 */
@Component
@RequiredArgsConstructor
public class ProblemContextCodec {
    public static final String SUMMARY_PREFIX = "历史会话摘要，仅描述用户与助手交流内容：\n";
    private final ObjectMapper objectMapper;

    /** 1、去除本次运行信息；2、验证工具配对；3、保存消息和隐藏快照引用。 */
    public String encode(List<LlmMessage> messages) {
        List<LlmMessage> history = messages.stream().filter(this::isHistory).toList();
        validate(history);
        ArrayNode array = objectMapper.createArrayNode();
        history.forEach(message -> array.add(encodeMessage(message)));
        return array.toString();
    }

    /** 读取完整历史并校验协议，损坏数据交由调用方从原始事件恢复。 */
    public List<LlmMessage> decode(String json) {
        JsonNode root = objectMapper.readTree(json);
        if (root == null || !root.isArray()) {
            throw new IllegalArgumentException("压缩历史格式不正确");
        }
        List<LlmMessage> messages = new ArrayList<>();
        root.forEach(node -> messages.add(decodeMessage(node)));
        if (messages.stream().anyMatch(message -> !isHistory(message))) {
            throw new IllegalArgumentException("压缩历史包含本次运行信息");
        }
        validate(messages);
        return List.copyOf(messages);
    }

    /** 系统消息仅允许两种已有摘要，其余内容每次重新生成。 */
    private boolean isHistory(LlmMessage message) {
        return message.role() != LlmMessage.Role.SYSTEM || message.content().startsWith(SUMMARY_PREFIX)
            || message.content().startsWith(ToolSummaryCodec.CONTEXT_PREFIX);
    }

    /** 保留模型协议字段，避免依赖协议对象的私有构造器进行反序列化。 */
    private ObjectNode encodeMessage(LlmMessage message) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("role", message.role().name());
        node.put("content", message.content());
        ArrayNode calls = node.putArray("toolCalls");
        for (ToolCall call : message.toolCalls()) {
            calls.addObject().put("id", call.id()).put("type", call.type())
                .put("name", call.name()).put("arguments", call.arguments());
        }
        ArrayNode results = node.putArray("toolResults");
        for (ToolResult result : message.toolResults()) {
            results.addObject().put("toolCallId", result.toolCallId()).put("toolName", result.toolName())
                .put("content", result.content()).put("snapshotKey", result.snapshotKey());
        }
        return node;
    }

    /** 按角色还原消息，工具结果中的快照引用只供 Harness 使用。 */
    private LlmMessage decodeMessage(JsonNode node) {
        if (!node.isObject() || !node.path("role").isTextual() || !node.path("content").isTextual()
            || !node.path("toolCalls").isArray() || !node.path("toolResults").isArray()) {
            throw new IllegalArgumentException("压缩历史消息字段不完整");
        }
        LlmMessage.Role role = LlmMessage.Role.valueOf(node.path("role").asText());
        String content = node.path("content").asText("");
        List<ToolCall> calls = new ArrayList<>();
        node.path("toolCalls").forEach(call -> calls.add(new ToolCall(call.path("id").asText(),
            call.path("type").asText(), call.path("name").asText(), call.path("arguments").asText())));
        List<ToolResult> results = new ArrayList<>();
        node.path("toolResults").forEach(result -> results.add(new ToolResult(result.path("toolCallId").asText(),
            result.path("toolName").asText(), result.path("content").asText(),
            result.path("snapshotKey").isTextual() ? result.path("snapshotKey").asText() : null)));
        return switch (role) {
            case SYSTEM -> LlmMessage.system(content);
            case USER -> LlmMessage.user(content);
            case ASSISTANT -> LlmMessage.assistant(content, calls);
            case TOOL -> LlmMessage.tool(results);
        };
    }

    /** 工具调用必须在下一条普通消息之前收齐结果，不能保存或发送残缺交互。 */
    public void validate(List<LlmMessage> messages) {
        Set<String> pending = new HashSet<>();
        for (LlmMessage message : messages) {
            if (message.role() == LlmMessage.Role.TOOL) {
                for (ToolResult result : message.toolResults()) {
                    if (!pending.remove(result.toolCallId())) {
                        throw AgentException.conflict("历史工具结果缺少对应调用，无法恢复上下文");
                    }
                }
                continue;
            }
            if (!pending.isEmpty()) {
                throw AgentException.conflict("历史工具调用缺少结果，无法恢复上下文");
            }
            for (ToolCall call : message.toolCalls()) {
                if (call.id() == null || call.id().isBlank() || !pending.add(call.id())) {
                    throw AgentException.conflict("历史工具调用编号不完整或重复");
                }
            }
        }
        if (!pending.isEmpty()) {
            throw AgentException.conflict("历史工具批次尚未完成，不能保存压缩历史");
        }
    }
}
