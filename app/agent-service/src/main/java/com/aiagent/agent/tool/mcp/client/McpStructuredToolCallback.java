package com.aiagent.agent.tool.mcp.client;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 保留 MCP structuredContent 和错误信封的工具回调，避免框架把结果降级为内容数组字符串。
 */
public class McpStructuredToolCallback implements ToolCallback {

    /** 与 MCP 服务端保持同步调用的原生客户端。 */
    private final McpSyncClient client;
    /** 提供给模型和 Agent 前置校验器的工具定义。 */
    private final ToolDefinition definition;
    /** 将 MCP 参数和 structuredContent 转换为 JSON。 */
    private final ObjectMapper objectMapper;

    /** 保留服务端工具名和 inputSchema，使模型调用与工具定义校验使用同一份定义。 */
    public McpStructuredToolCallback(McpSyncClient client, McpSchema.Tool tool, ObjectMapper objectMapper) {
        this.client = client;
        this.objectMapper = objectMapper;
        this.definition = ToolDefinition.builder().name(tool.name()).description(tool.description())
            .inputSchema(serialize(tool.inputSchema())).build();
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return definition;
    }

    @Override
    public String call(String arguments) {
        return call(arguments, null);
    }

    /** 把模型参数和工具定义哈希发送给 MCP 服务，
     * 并保留服务端返回的结构化结果协议。 */
    @Override
    public String call(String arguments, ToolContext toolContext) {
        Map<String, Object> argumentMap = deserializeArguments(arguments);
        Map<String, Object> meta = toolContext == null ? Map.of() : toolContext.getContext();
        McpSchema.CallToolRequest request = McpSchema.CallToolRequest.builder()
            .name(definition.name()).arguments(argumentMap).meta(meta).build();
        McpSchema.CallToolResult response = client.callTool(request);
        if (response.structuredContent() != null) {
            return serialize(response.structuredContent());
        }
        return extractTextContent(response.content());
    }

    private Map<String, Object> deserializeArguments(String arguments) {
        try {
            return objectMapper.readValue(arguments, new TypeReference<>() {
            });
        } catch (JacksonException exception) {
            throw new IllegalArgumentException("工具参数不是合法 JSON 对象", exception);
        }
    }

    private String extractTextContent(List<McpSchema.Content> content) {
        if (content == null || content.size() != 1 || !(content.get(0) instanceof McpSchema.TextContent text)) {
            throw new IllegalStateException("MCP 工具没有返回唯一的结构化文本结果");
        }
        return text.text();
    }

    private String serialize(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("MCP 工具定义或结果序列化失败", exception);
        }
    }
}
