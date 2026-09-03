package com.aiagent.agent.tool.mcp.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.ArrayNode;

/**
 * MCP 工具定义哈希计算器。
 *
 * <p>Spring AI 的 ToolDefinition 当前暴露名称、描述和输入 Schema，
 * 因此 agent 与 mcp-service 使用这些字段计算同一份工具定义哈希。</p>
 */
@Component
public class McpToolSchemaHashCalculator {

    private static final String TOOL_RESULT_PROTOCOL_VERSION = "1";

    private final ObjectMapper objectMapper;

    public McpToolSchemaHashCalculator(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /** 为工具定义生成稳定哈希，用于发现 Agent 与 MCP 服务之间的工具定义不一致。 */
    public String calculate(ToolDefinition toolDefinition) {
        try {
            ObjectNode canonical = objectMapper.createObjectNode();
            canonical.put("description", nullToEmpty(toolDefinition.description()));
            canonical.set("inputSchema",
                canonicalize(objectMapper.readTree(toolDefinition.inputSchema())));
            canonical.put("name", toolDefinition.name());
            canonical.put("resultProtocolVersion", TOOL_RESULT_PROTOCOL_VERSION);
            return sha256(canonical.toString());
        } catch (JacksonException exception) {
            throw new IllegalArgumentException(
                "工具输入 Schema 不是合法 JSON: " + toolDefinition.name(), exception);
        }
    }

    private JsonNode canonicalize(JsonNode node) {
        if (node == null) {
            return node;
        }
        if (node.isArray()) {
            ArrayNode array = objectMapper.createArrayNode();
            node.values().forEach(item -> array.add(canonicalize(item)));
            return array;
        }
        if (!node.isObject()) {
            return node;
        }
        ObjectNode sorted = objectMapper.createObjectNode();
        node.properties().stream().sorted(Map.Entry.comparingByKey())
            .forEach(entry -> sorted.set(entry.getKey(), canonicalize(entry.getValue())));
        return sorted;
    }

    private String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(64);
            for (byte item : digest) {
                result.append(String.format("%02x", item));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("JDK 不支持 SHA-256", exception);
        }
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
