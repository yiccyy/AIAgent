package com.aiagent.agent.tool.internal;

import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.tool.model.PreparedToolExecution;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolDefinition;
import com.aiagent.agent.tool.model.ToolErrorType;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.model.ToolResultStatus;
import com.aiagent.agent.tool.service.ToolResultSnapshotReadRequest;
import com.aiagent.agent.tool.service.ToolResultSnapshotReadResult;
import com.aiagent.agent.tool.service.ToolResultSnapshotReader;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 为模型提供工具结果快照的只读回读能力，不暴露 KV 的真实地址和存储实现。
 */
@Component
@RequiredArgsConstructor
public class ToolResultSnapshotToolProvider {

    /** 模型使用的快照回读工具名称。 */
    public static final String READ_TOOL_RESULT_SNAPSHOT = "readToolResultSnapshot";

    private final ToolResultSnapshotReader snapshotReader;
    private final ToolCallProperties toolCallProperties;
    private final ObjectMapper objectMapper;

    /** 返回快照回读工具定义，模型只有拿到快照 key 后才应调用该工具。 */
    public List<ToolDefinition> getTools() {
        return List.of(new ToolDefinition(READ_TOOL_RESULT_SNAPSHOT,
            "按大工具结果提供的快照 key 分页读取原始结果片段，不会重新查询线上系统",
            readSchema()));
    }

    /** 判断工具是否属于 Harness 提供的快照只读工具。 */
    public boolean isInternalTool(String toolName) {
        return READ_TOOL_RESULT_SNAPSHOT.equals(toolName);
    }

    /** 执行快照回读，严格限制任务范围、偏移量和单次读取长度。 */
    public ToolExecutionResult runTool(String taskId, PreparedToolExecution execution) {
        ToolCall call = execution.toolCall();
        try {
            JsonNode arguments = objectMapper.readTree(execution.argumentsJson());
            String snapshotKey = requiredText(arguments, "snapshotKey");
            int offset = optionalNonNegativeInt(arguments, "offset", 0);
            int limit = optionalPositiveInt(arguments, "limit", toolCallProperties.getMaxResultCharacters());
            if (limit > toolCallProperties.getMaxResultCharacters()) {
                throw new IllegalArgumentException("单次快照读取长度超过工具结果预算");
            }
            ToolResultSnapshotReadResult readResult = snapshotReader.read(taskId,
                new ToolResultSnapshotReadRequest(snapshotKey, offset, limit));
            if (!readResult.available()) {
                return ToolExecutionResult.error(call.id(), call.name(), ToolErrorType.DEPENDENCY_NOT_READY,
                    false, 0).withCallDetails(execution.argumentsJson(), 0);
            }
            if (!readResult.found()) {
                return ToolExecutionResult.remoteFailure(call.id(), call.name(), ToolResultStatus.FAILED,
                    readResult.message(), ToolErrorType.INVALID_ARGUMENTS, 1)
                    .withCallDetails(execution.argumentsJson(), 0);
            }
            return ToolExecutionResult.success(call.id(), call.name(), ToolResultStatus.SUCCESS,
                "快照片段读取完成", toResultNode(readResult), 1)
                .withCallDetails(execution.argumentsJson(), 0);
        } catch (JacksonException | IllegalArgumentException exception) {
            return ToolExecutionResult.remoteFailure(call.id(), call.name(), ToolResultStatus.REJECTED,
                exception.getMessage(), ToolErrorType.INVALID_ARGUMENTS, 0)
                .withCallDetails(execution.argumentsJson(), 0);
        }
    }

    /** 将回读结果转换为模型可继续分页的结构化结果。 */
    private ObjectNode toResultNode(ToolResultSnapshotReadResult readResult) {
        ObjectNode result = objectMapper.createObjectNode();
        result.put("snapshotRead", true);
        result.put("offset", readResult.offset());
        result.put("nextOffset", readResult.nextOffset());
        result.put("resultComplete", readResult.nextOffset() < 0);
        result.put("totalCharacters", readResult.totalCharacters());
        if (readResult.contentHash() != null) {
            result.put("contentHash", readResult.contentHash());
        }
        result.put("content", readResult.content());
        return result;
    }

    /** 读取必填快照 key，避免模型使用空 key 访问存储。 */
    private String requiredText(JsonNode arguments, String name) {
        JsonNode value = arguments == null ? null : arguments.get(name);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException("缺少合法快照 key");
        }
        return value.asText().trim();
    }

    /** 读取非负偏移量，拒绝负数和非数字类型。 */
    private int optionalNonNegativeInt(JsonNode arguments, String name, int defaultValue) {
        JsonNode value = arguments == null ? null : arguments.get(name);
        if (value == null) {
            return defaultValue;
        }
        if (!value.isIntegralNumber() || value.asInt() < 0) {
            throw new IllegalArgumentException(name + " 必须是非负整数");
        }
        return value.asInt();
    }

    /** 读取正整数长度，拒绝零值和非数字类型。 */
    private int optionalPositiveInt(JsonNode arguments, String name, int defaultValue) {
        JsonNode value = arguments == null ? null : arguments.get(name);
        if (value == null) {
            return defaultValue;
        }
        if (!value.isIntegralNumber() || value.asInt() <= 0) {
            throw new IllegalArgumentException(name + " 必须是正整数");
        }
        return value.asInt();
    }

    /** 声明快照 key、分页偏移量和单次读取长度。 */
    private String readSchema() {
        return "{" +
            "\"type\":\"object\",\"required\":[\"snapshotKey\"]," +
            "\"properties\":{" +
            "\"snapshotKey\":{\"type\":\"string\"}," +
            "\"offset\":{\"type\":\"integer\",\"minimum\":0}," +
            "\"limit\":{\"type\":\"integer\",\"minimum\":1}" +
            "}}";
    }
}
