package com.aiagent.mcp.tool.specification;

import com.aiagent.mcp.client.McpUserContext;
import com.aiagent.mcp.exception.McpToolSchemaMismatchException;
import com.aiagent.mcp.tool.constant.ToolResultConstants;
import com.aiagent.mcp.tool.service.McpToolPublicationService;
import com.aiagent.mcp.tool.service.McpToolExecutionResult;
import com.aiagent.mcp.tool.service.McpToolExecutionService;
import com.aiagent.mcp.tool.service.McpToolSchemaHashService;

import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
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
    private final McpToolExecutionService executionService;

    public McpToolSpecificationFactory(McpToolSchemaHashService schemaHashService, ObjectMapper objectMapper,
        ObjectProvider<McpToolPublicationService> publicationServiceProvider,
        McpToolExecutionService executionService) {
        this.schemaHashService = schemaHashService;
        this.objectMapper = objectMapper;
        this.publicationServiceProvider = publicationServiceProvider;
        this.executionService = executionService;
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

    /** 1、绑定可信上游身份；2、校验发布与幂等归属；3、执行并封装结果；4、释放身份作用域。 */
    private <T> McpSchema.CallToolResult execute(McpSchema.CallToolRequest request, McpToolHandler<T> handler) {
        try (McpUserContext ignored = McpUserContext.open(request.meta())) {
            //调用方请求来了之后，先判断下工具是否已经发布，未发布则拒绝调用
            publicationServiceProvider.getObject().ensureExposed(handler.getToolName());
            Object key = request.meta() == null ? null : request.meta().get("idempotencyKey");
            McpToolExecutionResult result = executionService.execute(key == null ? null : String.valueOf(key),
                handler.getToolName(), McpUserContext.scopedArguments(request.arguments()),
                () -> executeHandler(handler, request));
            return serializeResult(result.getEnvelope(), result.isError());
        } catch (RuntimeException exception) {
            return serializeResult(failureEnvelope(exception), true);
        }
    }

    /** 业务异常也必须作为工具终态保存，重复请求才能取得同一份错误结果。 */
    private <T> McpToolExecutionResult executeHandler(McpToolHandler<T> handler,
        McpSchema.CallToolRequest request) {
        try {
            schemaHashService.validate(handler.getToolName(), request.meta());
            T toolRequest = objectMapper.convertValue(request.arguments(), handler.getRequestType());
            return new McpToolExecutionResult(handler.execute(toolRequest, request.meta()), false);
        } catch (RuntimeException exception) {
            return new McpToolExecutionResult(failureEnvelope(exception), true);
        }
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
        if (exception instanceof RejectedExecutionException) {
            return emptyResultEnvelope(ToolResultConstants.REJECTED, ToolResultConstants.RESOURCE_BUSY);
        }
        if (exception instanceof IllegalArgumentException) {
            return emptyResultEnvelope(ToolResultConstants.REJECTED, ToolResultConstants.INVALID_REQUEST);
        }
        // 写操作的任意非参数异常都可能发生在下游生效后，必须由原幂等键重试核对。
        return emptyResultEnvelope(ToolResultConstants.UNKNOWN, ToolResultConstants.RESULT_UNKNOWN);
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

    private Map<String, Object> outputSchema() {
        Map<String, Object> properties = Map.of(
            "status", Map.of("type", "string"),
            "description", Map.of("type", "string", "minLength", 1),
            "result", Map.of());
        return Map.of("type", "object", "properties", properties,
            "required", java.util.List.of("status", "description", "result"), "additionalProperties", false);
    }
}
