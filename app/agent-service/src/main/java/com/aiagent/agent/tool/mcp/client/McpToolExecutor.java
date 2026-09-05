package com.aiagent.agent.tool.mcp.client;

import com.aiagent.agent.tool.api.ToolInvocationTarget;
import com.aiagent.agent.tool.model.ToolDefinition;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.List;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** MCP 工具执行器，保留 structuredContent 和标准错误信封，避免结果被降级为普通文本。 */
public class McpToolExecutor implements ToolInvocationTarget {

    /** 与 MCP 服务端通信的原生客户端。 */
    private final McpSyncClient client;
    /** 提供给模型和 Agent 前置校验器的工具定义。 */
    private final ToolDefinition definition;
    /** 将 MCP 参数和 structuredContent 转换为 JSON。 */
    private final ObjectMapper objectMapper;

    /** 保留服务端工具名和 inputSchema，使模型调用与工具定义校验使用同一份定义。 */
    public McpToolExecutor(McpSyncClient client, McpSchema.Tool tool, ObjectMapper objectMapper) {
        this.client = client;
        this.objectMapper = objectMapper;
        this.definition = new ToolDefinition(tool.name(), tool.description(), serialize(tool.inputSchema()));
    }

    /** 返回 MCP 服务端当前声明的工具定义。 */
    public ToolDefinition getDefinition() {
        return definition;
    }

    /** 把模型参数和工具定义哈希发送给 MCP 服务，并保留服务端返回的结构化结果协议。
     * 这样可避免 MCP 结构化结果在框架边界被降级。 */
    @Override
    public String invoke(String arguments, Map<String, Object> context) {
        Map<String, Object> argumentMap = deserializeArguments(arguments);
        Map<String, Object> meta = context == null ? Map.of() : context;
        McpSchema.CallToolRequest request = McpSchema.CallToolRequest.builder()
            .name(definition.name()).arguments(argumentMap).meta(meta).build();
        McpSchema.CallToolResult response = client.callTool(request);
        if (response.structuredContent() != null) {
            return serialize(response.structuredContent());
        }
        return extractTextContent(response.content());
    }

    /** 把模型参数解析为 MCP 要求的 JSON 对象。 */
    private Map<String, Object> deserializeArguments(String arguments) {
        try {
            return objectMapper.readValue(arguments, new TypeReference<>() {
            });
        } catch (JacksonException exception) {
            throw new IllegalArgumentException("工具参数不是合法 JSON 对象", exception);
        }
    }

    /** 仅接受 MCP 返回的唯一结构化文本，避免多个内容块被错误拼接。 */
    private String extractTextContent(List<McpSchema.Content> content) {
        if (content == null || content.size() != 1 || !(content.get(0) instanceof McpSchema.TextContent text)) {
            throw new IllegalStateException("MCP 工具没有返回唯一的结构化文本结果");
        }
        return text.text();
    }

    /** 序列化工具定义或结构化结果，失败时转为明确的执行异常。 */
    private String serialize(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("MCP 工具定义或结果序列化失败", exception);
        }
    }
}
