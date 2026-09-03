package com.aiagent.agent.tool.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * 生成稳定的工具调用比较键，用于识别重复查询。
 */
@Component
@RequiredArgsConstructor
public class ToolCallComparisonKeyGenerator {

    private final ObjectMapper objectMapper;

    /** 为工具名和参数生成稳定比较键，用于识别语义相同的重复工具调用。 */
    public String generateComparisonKey(AssistantMessage.ToolCall toolCall) {
        String arguments = toolCall.arguments() == null ? "{}" : toolCall.arguments().trim();
        return toolCall.name() + '\n' + canonicalizeArguments(arguments);
    }

    /** 规范化工具参数 JSON，使字段顺序不同的等价请求得到同一个比较键。 */
    private String canonicalizeArguments(String arguments) {
        try {
            Object parsedArguments = objectMapper.readValue(arguments, Object.class);
            return objectMapper.writeValueAsString(sortRecursively(parsedArguments));
        } catch (JacksonException | IllegalArgumentException exception) {
            return arguments;
        }
    }

    /** 递归规范化 JSON 对象，同时保留数组顺序和标量值语义。 */
    private Object sortRecursively(Object value) {
        if (value instanceof Map<?, ?> mapValue) {
            Map<String, Object> sortedMap = new TreeMap<>();
            mapValue.forEach((key, nestedValue) ->
                sortedMap.put(String.valueOf(key), sortRecursively(nestedValue)));
            return sortedMap;
        }
        if (value instanceof List<?> listValue) {
            List<Object> sortedList = new ArrayList<>(listValue.size());
            listValue.forEach(item -> sortedList.add(sortRecursively(item)));
            return sortedList;
        }
        return value;
    }
}
