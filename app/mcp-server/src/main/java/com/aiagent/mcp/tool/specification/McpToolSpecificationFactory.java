package com.aiagent.mcp.tool.specification;

import com.aiagent.mcp.exception.McpToolSchemaMismatchException;
import com.aiagent.mcp.tool.constant.ToolResultConstants;
import com.aiagent.mcp.tool.service.McpToolPublicationService;
import com.aiagent.mcp.tool.service.McpToolSchemaHashService;

import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.ai.util.json.schema.JsonSchemaGenerator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * MCP 工具 Specification 工厂，生成 MCP 工具定义
 */
@Component
public class McpToolSpecificationFactory {

    private final McpToolSchemaHashService schemaHashService;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<McpToolPublicationService> publicationServiceProvider;

    public McpToolSpecificationFactory(McpToolSchemaHashService schemaHashService, ObjectMapper objectMapper,
        ObjectProvider<McpToolPublicationService> publicationServiceProvider) {
        this.schemaHashService = schemaHashService;
        this.objectMapper = objectMapper;
        this.publicationServiceProvider = publicationServiceProvider;
    }

    /**
     * 创建步骤：
     * 1、根据请求类型生成输入 Schema；
     * 2、创建工具定义；
     * 3、绑定统一执行入口；
     * 4、返回 Spring AI MCP 可注册的 Specification。
     */
    public <T> McpStatelessServerFeatures.SyncToolSpecification create(McpToolHandler<T> handler) {
        McpSchema.Tool definition = McpSchema.Tool.builder()
            .name(handler.getToolName())
            .description(handler.getToolDescription())
            .inputSchema(generateInputSchema(handler.getRequestType()))
            .outputSchema(outputSchema())
            .build();
        return McpStatelessServerFeatures.SyncToolSpecification.builder()
            //创建tool
            .tool(definition)
            //绑定统一的 callHandler。真正发起调用的执行方法
            .callHandler((transport, request) -> execute(request, handler))
            .build();
    }

    /** 统一完成发布校验、Schema 校验、类型转换和结果封装。 */
    private <T> McpSchema.CallToolResult execute(McpSchema.CallToolRequest request, McpToolHandler<T> handler) {
        Map<String, Object> envelope;
        boolean error = false;
        try {
            //调用方请求来了之后，先判断下工具是否已经发布，未发布则拒绝调用
            publicationServiceProvider.getObject().ensureExposed(handler.getToolName());
            schemaHashService.validate(handler.getToolName(), request.meta());
            T toolRequest = objectMapper.convertValue(request.arguments(), handler.getRequestType());
            envelope = handler.execute(toolRequest);
        } catch (RuntimeException exception) {
            error = true;
            envelope = failureEnvelope(exception);
        }
        return serializeResult(envelope, error);
    }

    private Map<String, Object> generateInputSchema(Class<?> requestType) {
        String schema = JsonSchemaGenerator.generateForType(requestType);
        try {
            return objectMapper.readValue(schema, new TypeReference<Map<String, Object>>() {
            });
        } catch (JacksonException exception) {
            throw new IllegalStateException(
                "MCP 工具输入 Schema 生成失败: " + requestType.getSimpleName(), exception);
        }
    }

    private McpSchema.CallToolResult serializeResult(Map<String, Object> envelope, boolean error) {
        try {
            String text = objectMapper.writeValueAsString(envelope);
            return McpSchema.CallToolResult.builder().addTextContent(text)
                .structuredContent(envelope).isError(error).build();
        } catch (JacksonException exception) {
            throw new IllegalStateException("MCP 工具结果序列化失败", exception);
        }
    }

    private Map<String, Object> failureEnvelope(RuntimeException exception) {
        if (hasCause(exception, McpToolSchemaMismatchException.class)) {
            return emptyResultEnvelope(ToolResultConstants.REJECTED, ToolResultConstants.TOOL_DEFINITION_CHANGED);
        }
        boolean uncertain = hasTimeoutCause(exception);
        String status = uncertain ? ToolResultConstants.UNKNOWN : ToolResultConstants.FAILED;
        String description = uncertain ? ToolResultConstants.RESULT_UNKNOWN : ToolResultConstants.EXECUTION_FAILED;
        return emptyResultEnvelope(status, description);
    }

    private Map<String, Object> emptyResultEnvelope(String status, String description) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("status", status);
        envelope.put("description", description);
        envelope.put("result", null);
        return envelope;
    }

    private boolean hasCause(Throwable throwable, Class<? extends Throwable> type) {
        for (Throwable current = throwable; current != null; current = current.getCause()) {
            if (type.isInstance(current)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasTimeoutCause(Throwable throwable) {
        for (Throwable current = throwable; current != null; current = current.getCause()) {
            if (current.getClass().getSimpleName().contains("Timeout")) {
                return true;
            }
        }
        return false;
    }

    private Map<String, Object> outputSchema() {
        Map<String, Object> properties = Map.of(
            "status", Map.of("type", "string"),
            "description", Map.of("type", "string", "minLength", 1),
            "result", Map.of());
        return Map.of("type", "object", "properties", properties,
            "required", java.util.List.of("status", "description", "result"), "additionalProperties", false);
    }
}
