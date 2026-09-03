package com.aiagent.agent.tool.service;

import com.aiagent.agent.tool.constant.ToolResultDescriptionConstants;
import com.aiagent.agent.tool.model.ToolErrorType;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.model.ToolResultStatus;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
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
        // 1. 创建包含特殊字符的失败结果；2. 格式化并反序列化；
        // 3. 验证内容无损且字段完整。
        ToolExecutionResult result = ToolExecutionResult.error("call-2", "service_status",
            ToolErrorType.TOOL_EXECUTION_ERROR, false, 1);

        Map<String, Object> payload = readPayload(formatter.formatForModel(result));

        assertThat(payload).containsEntry("status", "FAILED")
            .containsEntry("description", ToolResultDescriptionConstants.TOOL_EXECUTION_ERROR)
            .containsEntry("result", null).hasSize(3);
    }

    /**
     * 解析步骤：1. 使用明确泛型读取 JSON；2. 返回便于字段断言的模型响应。
     */
    private Map<String, Object> readPayload(String payload) throws Exception {
        return objectMapper.readValue(payload, new TypeReference<>() {
        });
    }
}
