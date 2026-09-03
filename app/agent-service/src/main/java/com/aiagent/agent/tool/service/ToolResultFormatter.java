package com.aiagent.agent.tool.service;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.tool.model.ToolExecutionResult;

import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * 将内部工具执行结果转换为模型可稳定消费的 JSON。
 */
@Component
@RequiredArgsConstructor
public class ToolResultFormatter {

    /** 负责将工具 result 中的结构化数据编码为模型可解析的 JSON。 */
    private final ObjectMapper objectMapper;

    /** 将内部工具结果裁剪为模型所需的稳定协议，并补充可追溯的证据标识。 */
    public String formatForModel(ToolExecutionResult result) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", result.getStatus().name());
        payload.put("description", result.getDescription());
        payload.put("result", result.getResult());
        if (!result.getEvidenceIds().isEmpty()) {
            payload.put("evidenceIds", result.getEvidenceIds());
        }
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JacksonException exception) {
            throw AgentException.dependencyUnavailable("工具结果序列化失败", exception);
        }
    }
}
