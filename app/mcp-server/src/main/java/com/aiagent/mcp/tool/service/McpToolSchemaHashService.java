package com.aiagent.mcp.tool.service;

import com.aiagent.mcp.exception.McpToolSchemaMismatchException;
import com.aiagent.mcp.tool.specification.McpToolDefinitions;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.Map;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.ArrayNode;

/**
 * MCP 工具定义哈希服务，保存当前进程实际注册工具的本地快照。
 */
@Service
public class McpToolSchemaHashService {

    private static final String EXPECTED_SCHEMA_HASH = "expectedSchemaHash";
    private static final String TOOL_RESULT_PROTOCOL_VERSION = "1";

    /** 延迟取得完整工具定义，避免工具发布服务和哈希服务互相初始化。 */
    private final ObjectProvider<McpToolDefinitions> toolDefinitions;
    /** 将 MCP 工具 Schema 转换为稳定 JSON。 */
    private final ObjectMapper objectMapper;
    /**
     * 每个工具对应的hash
     * key 工具名
     * value 对应工具的hash值
     */
    /** 当前 MCP 进程冻结的工具名到工具定义哈希映射。 */
    private final Map<String, String> localHashes = new LinkedHashMap<>();
    /** 防止首次调用并发触发重复初始化。 */
    private volatile boolean initialized;

    public McpToolSchemaHashService(
        ObjectProvider<McpToolDefinitions> toolDefinitions,
        ObjectMapper objectMapper) {
        this.toolDefinitions = toolDefinitions;
        this.objectMapper = objectMapper;
    }

    /** 冻结 MCP 服务进程内的工具定义哈希，防止 Agent 使用旧 Schema 调用当前工具。
     *
     * 执行步骤：1、读取 Spring AI 实际注册的工具定义；
     * 2、计算本地 hash；3、冻结进程内快照。
     *
     * <p>快照只在启动时建立，避免一次任务执行过程中工具定义发生隐式变化。</p>
     */
    public synchronized void initialize() {
        if (initialized) {
            return;
        }
        McpToolDefinitions definitions = toolDefinitions.getIfAvailable();
        if (definitions == null) {
            throw new IllegalStateException("MCP 工具定义尚未初始化");
        }
        definitions.getDefinitions().forEach(definition -> {
            String name = definition.getToolName();
            String previous = localHashes.putIfAbsent(name, calculate(definition.getSpecification().tool()));
            if (previous != null) {
                throw new IllegalStateException("MCP 工具名称重复: " + name);
            }
        });
        initialized = true;
    }

    /** 校验 Agent 请求携带的工具定义哈希，拒绝与服务端当前定义不一致的旧调用。 */
    public void validate(String toolName, Map<String, Object> requestMeta) {
        initialize();
        String requestHash = requestMeta == null ? null : String.valueOf(requestMeta.get(EXPECTED_SCHEMA_HASH));
        String actual = localHashes.get(toolName);
        if (actual == null) {
            throw new IllegalStateException("MCP 工具不存在: " + toolName);
        }
        if (!actual.equals(requestHash)) {
            throw new McpToolSchemaMismatchException(toolName, requestHash, actual);
        }
    }

    /** 返回当前 MCP 服务使用的不可变工具定义快照，供诊断和测试核对。 */
    public Map<String, String> snapshot() {
        initialize();
        return Map.copyOf(localHashes);
    }

    private String calculate(McpSchema.Tool tool) {
        ObjectNode canonical = objectMapper.createObjectNode();
        canonical.put("description", tool.description() == null ? "" : tool.description());
        canonical.set("inputSchema", canonicalize(objectMapper.valueToTree(tool.inputSchema())));
        canonical.put("name", tool.name());
        canonical.put("resultProtocolVersion", TOOL_RESULT_PROTOCOL_VERSION);
        return sha256(canonical.toString());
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
}
