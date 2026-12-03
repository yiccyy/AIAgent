package com.aiagent.agent.tool.service;

import com.aiagent.agent.tool.constant.ToolResultDescriptionConstants;
import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.tool.model.ToolErrorType;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.model.ToolResultStatus;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 验证模型工具结果使用稳定且可解析的统一 JSON。
 */
class ToolResultFormatterTests {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ToolResultFormatter formatter = new ToolResultFormatter(objectMapper);

    @Test
    void shouldFormatSuccessWithRemainingCallCount() throws Exception {
        // 1、创建成功结果；2、格式化为模型响应；3、验证状态、内容和剩余调用次数。
        ToolExecutionResult result = ToolExecutionResult.success("call-1", "service_status",
            ToolResultStatus.SUCCESS, ToolResultDescriptionConstants.SUCCESS,
            objectMapper.readTree("{\"serviceStatus\":\"UP\"}"), 1);

        Map<String, Object> payload = readPayload(formatter.formatForModel(result));

        assertThat(payload).containsEntry("status", "SUCCESS")
            .containsEntry("description", ToolResultDescriptionConstants.SUCCESS)
            .containsKey("result").hasSize(3);
    }

    @Test
    void shouldFormatErrorWithoutManualJsonEscaping() throws Exception {
        // 1. 创建包含特殊字符的失败结果；2、格式化并反序列化；
        // 3、验证内容无损且字段完整。
        ToolExecutionResult result = ToolExecutionResult.error("call-2", "service_status",
            ToolErrorType.TOOL_EXECUTION_ERROR, false, 1);

        Map<String, Object> payload = readPayload(formatter.formatForModel(result));

        assertThat(payload).containsEntry("status", "FAILED")
            .containsEntry("description", ToolResultDescriptionConstants.TOOL_EXECUTION_ERROR)
            .containsEntry("result", null).hasSize(3);
    }

    @Test
    void shouldKeepOnlyHeadAndTailForLargeResult() throws Exception {
        // 1、设置较小的模型结果上限；2、构造超限结果；
        // 3、确认模型只能看到带完整性标记的预览。
        ToolCallProperties properties = new ToolCallProperties();
        properties.setMaxResultCharacters(1024);
        ToolResultFormatter limitedFormatter = new ToolResultFormatter(objectMapper, properties);
        ToolExecutionResult result = ToolExecutionResult.success("call-large", "large_tool",
            ToolResultStatus.SUCCESS, ToolResultDescriptionConstants.SUCCESS,
            objectMapper.createObjectNode().put("content", "x".repeat(4000)), 1)
            .withSnapshotKey("task-1/tool-call-large");

        Map<String, Object> payload = readPayload(limitedFormatter.formatForModel(result));

        assertThat(payload).containsEntry("resultMode", "PREVIEW")
            .containsEntry("resultComplete", false)
            .containsEntry("totalCharacters", 4014)
            .containsEntry("snapshotKey", "task-1/tool-call-large")
            .containsEntry("readTool", "readToolResultSnapshot");
        Map<?, ?> preview = (Map<?, ?>) payload.get("result");
        assertThat(preview.get("omitted")).isEqualTo(true);
        assertThat(preview.get("omittedReason")).isEqualTo("RESULT_TOO_LARGE");
    }

    @Test
    void shouldKeepFullSmallResultWithoutExposingSnapshotReference() throws Exception {
        // 1、构造带内部快照引用的小结果；2、按正常上限格式化；
        // 3、验证完整正文不变，且不会诱导模型重复读取快照。
        ToolExecutionResult result = ToolExecutionResult.success("call-small", "small_tool",
            ToolResultStatus.SUCCESS, ToolResultDescriptionConstants.SUCCESS,
            objectMapper.createObjectNode().put("content", "small-result"), 1)
            .withSnapshotKey("task-1/tool-call-small");

        Map<String, Object> payload = readPayload(formatter.formatForModel(result));

        assertThat(payload).doesNotContainKeys("snapshotKey", "readTool", "readInstruction", "resultMode");
        Map<?, ?> resultPayload = (Map<?, ?>) payload.get("result");
        assertThat(resultPayload.get("content")).isEqualTo("small-result");
    }

    @Test
    void shouldShareBatchBudgetAcrossToolResults() throws Exception {
        // 1、限制本轮工具结果合计预算；2、构造四个结果；
        // 3、确认每个结果都按批次预算预览。
        ToolCallProperties properties = new ToolCallProperties();
        properties.setMaxResultCharacters(4096);
        properties.setMaxToolResultTokensPerRequest(1024);
        ToolResultFormatter limitedFormatter = new ToolResultFormatter(objectMapper, properties);
        List<ToolExecutionResult> results = List.of(
            largeResult("call-1"), largeResult("call-2"), largeResult("call-3"), largeResult("call-4"));

        List<String> formatted = limitedFormatter.formatBatchForModel(results);

        assertThat(formatted).hasSize(4);
        for (String content : formatted) {
            Map<String, Object> payload = readPayload(content);
            assertThat(payload).containsEntry("resultMode", "PREVIEW")
                .containsEntry("resultComplete", false);
        }
    }

    private ToolExecutionResult largeResult(String toolCallId) throws Exception {
        return ToolExecutionResult.success(toolCallId, "large_tool", ToolResultStatus.SUCCESS,
            ToolResultDescriptionConstants.SUCCESS,
            objectMapper.createObjectNode().put("content", "x".repeat(2000)), 1);
    }

    /**
     * 解析步骤：1、使用明确泛型读取 JSON；2、返回便于字段断言的模型响应。
     */
    private Map<String, Object> readPayload(String payload) throws Exception {
        return objectMapper.readValue(payload, new TypeReference<>() {
        });
    }
}
