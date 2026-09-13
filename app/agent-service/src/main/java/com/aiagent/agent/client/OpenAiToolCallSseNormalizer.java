package com.aiagent.agent.client;

import com.aiagent.agent.observability.HarnessLog;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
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
    /** 一个响应只记录一次原始用量，避免每个流分片重复写日志。 */
    private final AtomicBoolean usageLogged = new AtomicBoolean();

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
            logUsage(rootNode);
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

    /** 记录供应商原始 SSE 中的真实用量，绕过兼容层对流末空 choices 的错误归零。 */
    private void logUsage(JsonNode rootNode) {
        JsonNode usageNode = rootNode.path("usage");
        if (!usageNode.isObject() || !usageLogged.compareAndSet(false, true)) {
            return;
        }
        HarnessLog.event("MODEL_USAGE_RAW_SSE", null).field("usageSource", "RAW_SSE")
            .field("promptTokens", usageNode.path("prompt_tokens").asInt(0))
            .field("completionTokens", usageNode.path("completion_tokens").asInt(0))
            .field("totalTokens", usageNode.path("total_tokens").asInt(0)).info();
    }

    /** 在多个模型候选中定位工具调用续传片段，保证每个片段归属稳定。
     *
     * 执行步骤：1. 遍历所有模型候选；2. 按候选序号和工具序号识别续传片段；
     * 3. 首个无 id 片段补充稳定的内部 id；后续重复 id 只保留首个值。
     * 为什么这样处理：Spring AI 会把首个片段直接转换为完整调用，
     * 缺少 id 会触发 Optional.get 异常。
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
            boolean firstOccurrence = observedToolCallIndexes.add(toolCallKey);
            if (firstOccurrence) {
                if (!hasUsableId(toolCallObject)) {
                    toolCallObject.put("id", syntheticToolCallId(choiceIndex, toolCallIndex));
                    changed = true;
                }
                continue;
            }
            if (toolCallObject.has("id")) {
                // 后续片段的 id 只用于确认调用归属，不能再次交给 Spring AI 作为新调用。
                toolCallObject.remove("id");
                changed = true;
            }
        }
        return changed;
    }

    /** 判断工具片段是否携带非空调用 id，空字符串同样视为缺失。 */
    private boolean hasUsableId(ObjectNode toolCallObject) {
        return toolCallObject.has("id") && !toolCallObject.path("id").asText().isBlank();
    }

    /** 为缺少调用 id 的首个片段生成稳定标识，保证同一响应内可被 Spring AI 正确合并。 */
    private String syntheticToolCallId(long choiceIndex, long toolCallIndex) {
        return "call-" + choiceIndex + "-" + toolCallIndex;
    }
}
