package com.aiagent.agent.client;

import java.util.HashSet;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 归一化 OpenAI 兼容接口的流式工具调用片段。
 */
@RequiredArgsConstructor
final class OpenAiToolCallSseNormalizer {

    private static final String SSE_DATA_PREFIX = "data:";
    private static final String SSE_DONE_MARKER = "[DONE]";

    private final ObjectMapper objectMapper;
    private final Set<String> observedToolCallIndexes = new HashSet<>();

    /** 归一化模型 SSE 工具调用片段，保证 Agent 能正确聚合跨数据块的调用参数。
     *
     * 执行步骤：1. 提取 SSE 数据载荷；2. 归一化重复工具调用标识；
     * 3. 重新序列化发生变化的载荷。
     */
    String normalize(String line) {
        if (line == null || !line.startsWith(SSE_DATA_PREFIX)) {
            return line;
        }
        String payload = line.substring(SSE_DATA_PREFIX.length()).trim();
        if (payload.isEmpty() || SSE_DONE_MARKER.equals(payload)) {
            return line;
        }
        try {
            JsonNode rootNode = objectMapper.readTree(payload);
            if (!normalizeToolCalls(rootNode)) {
                return line;
            }
            return SSE_DATA_PREFIX + " " + objectMapper.writeValueAsString(rootNode);
        }
        catch (RuntimeException exception) {
            // 兼容层不能覆盖 SDK 自身的协议校验，无法解析时保留原始数据交给下游处理。
            return line;
        }
    }

    /** 在多个模型候选中定位工具调用续传片段，保证每个片段归属稳定。
     *
     * 执行步骤：1. 遍历所有模型候选；2. 按候选序号和工具序号识别续传片段；
     * 3. 移除续传片段中的重复 id，避免 Spring AI 将其误判为新调用。
     */
    private boolean normalizeToolCalls(JsonNode rootNode) {
        JsonNode choicesNode = rootNode.path("choices");
        if (!choicesNode.isArray()) {
            return false;
        }
        boolean changed = false;
        for (JsonNode choiceNode : choicesNode) {
            long choiceIndex = choiceNode.path("index").asLong(-1);
            if (choiceIndex < 0) {
                continue;
            }
            JsonNode toolCallsNode = choiceNode.path("delta").path("tool_calls");
            changed |= normalizeChoiceToolCalls(choiceIndex, toolCallsNode);
        }
        return changed;
    }

    /** 清理同一工具调用续传片段中的重复 id，避免模型聚合后出现重复调用标识。 */
    private boolean normalizeChoiceToolCalls(long choiceIndex, JsonNode toolCallsNode) {
        if (!toolCallsNode.isArray()) {
            return false;
        }
        boolean changed = false;
        for (JsonNode toolCallNode : toolCallsNode) {
            if (!(toolCallNode instanceof ObjectNode toolCallObject)) {
                continue;
            }
            long toolCallIndex = toolCallObject.path("index").asLong(-1);
            if (toolCallIndex < 0) {
                continue;
            }
            String toolCallKey = choiceIndex + ":" + toolCallIndex;
            if (!observedToolCallIndexes.add(toolCallKey) && toolCallObject.has("id")) {
                toolCallObject.remove("id");
                changed = true;
            }
        }
        return changed;
    }
}
