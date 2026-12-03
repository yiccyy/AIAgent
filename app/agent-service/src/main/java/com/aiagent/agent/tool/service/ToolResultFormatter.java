package com.aiagent.agent.tool.service;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.tool.model.ToolExecutionResult;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 将内部工具执行结果转换为模型可稳定消费的 JSON。
 */
@Component
public class ToolResultFormatter {

    /** 负责将工具 result 中的结构化数据编码为模型可解析的 JSON。 */
    private final ObjectMapper objectMapper;
    /** 控制模型可见结果大小，避免大结果直接占满下一轮上下文。 */
    private final ToolCallProperties toolCallProperties;

    /** 使用生产配置创建结果格式化器，保证服务端和模型使用同一结果上限。 */
    @Autowired
    public ToolResultFormatter(ObjectMapper objectMapper, ToolCallProperties toolCallProperties) {
        this.objectMapper = objectMapper;
        this.toolCallProperties = toolCallProperties;
    }

    /** 使用默认结果上限创建测试格式化器，兼容不依赖 Spring 容器的单元测试。 */
    public ToolResultFormatter(ObjectMapper objectMapper) {
        this(objectMapper, new ToolCallProperties());
    }

    /** 将内部工具结果转换为稳定协议；大结果只展示可识别的首尾预览和完整性信息。 */
    public String formatForModel(ToolExecutionResult result) {
        return formatForModel(result, toolCallProperties.getMaxResultCharacters());
    }

    /** 按本轮工具结果合计预算格式化结果，避免多个并行结果同时占满上下文。 */
    public List<String> formatBatchForModel(List<ToolExecutionResult> results) {
        if (results.isEmpty()) {
            return List.of();
        }
        int batchCharacterLimit = toolCallProperties.getMaxToolResultTokensPerRequest() * 2;
        int perResultLimit = Math.max(512, batchCharacterLimit / results.size());
        int perResultCharacterLimit = Math.min(perResultLimit, toolCallProperties.getMaxResultCharacters());
        return results.stream().map(result -> formatForModel(result, perResultCharacterLimit)).toList();
    }

    /** 按指定结果字符上限生成模型可见结果，供单结果和整批结果复用。 */
    private String formatForModel(ToolExecutionResult result, int maxResultCharacters) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", result.getStatus().name());
        payload.put("description", result.getDescription());
        addResultView(payload, result, maxResultCharacters);
        if (!result.getEvidenceIds().isEmpty()) {
            payload.put("evidenceIds", result.getEvidenceIds());
        }
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JacksonException exception) {
            throw AgentException.dependencyUnavailable("工具结果序列化失败", exception);
        }
    }

    /** 判断结果大小并选择完整结果或预览结果，避免截断 JSON 后产生非法协议。 */
    private void addResultView(Map<String, Object> payload, ToolExecutionResult toolResult,
        int maxResultCharacters) throws JacksonException {
        JsonNode result = toolResult.getResult();
        if (result == null) {
            payload.put("result", null);
            return;
        }
        String serializedResult = objectMapper.writeValueAsString(result);
        if (serializedResult.codePointCount(0, serializedResult.length()) <= maxResultCharacters) {
            payload.put("result", result);
            return;
        }
        payload.put("resultMode", "PREVIEW");
        payload.put("resultComplete", false);
        payload.put("totalCharacters", serializedResult.codePointCount(0, serializedResult.length()));
        addSnapshotReference(payload, toolResult);
        payload.put("result", createPreview(serializedResult, maxResultCharacters));
    }

    /**
     * 大结果正文已经省略，必须立即附加回读入口；
     * 小结果的引用在老化前仅由 Harness 内部保存。
     */
    private void addSnapshotReference(Map<String, Object> payload, ToolExecutionResult toolResult) {
        if (toolResult.getSnapshotKey() != null) {
            payload.put("snapshotKey", toolResult.getSnapshotKey());
            payload.put("readTool", "readToolResultSnapshot");
            payload.put("readInstruction", "如需查看中间内容，请调用 readToolResultSnapshot，"
                + "按 snapshotKey 分页读取");
        }
    }

    /** 生成合法 JSON 预览，保留首尾内容并明确中间内容未展示。 */
    private ObjectNode createPreview(String serializedResult, int maxResultCharacters) {
        int previewBudget = Math.max(128, maxResultCharacters - 512);
        int headLength = previewBudget / 2;
        int tailLength = previewBudget - headLength;
        ObjectNode preview = objectMapper.createObjectNode();
        preview.put("format", "SERIALIZED_JSON");
        preview.put("head", prefixByCodePoint(serializedResult, headLength));
        preview.put("tail", suffixByCodePoint(serializedResult, tailLength));
        preview.put("omitted", true);
        preview.put("omittedReason", "RESULT_TOO_LARGE");
        return preview;
    }

    /** 按 Unicode 码点截取开头，避免中文或表情被半个代理项截断。 */
    private String prefixByCodePoint(String value, int maximum) {
        if (value.codePointCount(0, value.length()) <= maximum) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, maximum));
    }

    /** 按 Unicode 码点截取结尾，保留大日志末尾的收敛信息。 */
    private String suffixByCodePoint(String value, int maximum) {
        int count = value.codePointCount(0, value.length());
        if (count <= maximum) {
            return value;
        }
        return value.substring(value.offsetByCodePoints(0, count - maximum));
    }
}
