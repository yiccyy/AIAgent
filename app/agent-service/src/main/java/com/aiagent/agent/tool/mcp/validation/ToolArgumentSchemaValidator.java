package com.aiagent.agent.tool.mcp.validation;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.tool.model.ToolDefinition;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 按每个工具自己的 inputSchema 校验模型参数。
 */
@Slf4j
@Component
public class ToolArgumentSchemaValidator {

    /** 读取 MCP 工具声明和模型参数，作为调用前参数校验的输入。 */
    private final ObjectMapper objectMapper;
    /** 按 Draft 2020-12 规则编译工具 inputSchema，保证参数约束与工具定义一致。 */
    private final SchemaRegistry schemaRegistry;
    /** 以 Schema 哈希缓存编译结果，避免重复编译相同工具输入定义。 */
    private final ConcurrentMap<String, Schema> schemas = new ConcurrentHashMap<>();

    public ToolArgumentSchemaValidator(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.schemaRegistry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
    }

    /** 校验模型参数是否符合工具输入定义，并只记录规则位置，避免日志泄露参数内容。
     * 参数内容不会进入校验日志。 */
    public boolean isValid(ToolDefinition definition, String schemaHash, JsonNode arguments) {
        Schema schema = schemas.computeIfAbsent(schemaHash, ignored -> compile(definition));
        List<com.networknt.schema.Error> errors = schema.validate(arguments);
        if (errors.isEmpty()) {
            return true;
        }
        List<String> errorLocations = errors.stream().limit(5)
            .map(error -> error.getInstanceLocation() + ":" + error.getKeyword()).toList();
        log.warn("工具参数未通过 Schema 校验，toolName={}，errors={}", definition.name(), errorLocations);
        return false;
    }

    /** 编译 MCP 声明的 inputSchema，编译失败按工具定义故障处理而不是归咎模型参数。 */
    private Schema compile(ToolDefinition definition) {
        try {
            JsonNode schemaNode = objectMapper.readTree(definition.inputSchema());
            return schemaRegistry.getSchema(schemaNode);
        } catch (RuntimeException exception) {
            throw AgentException.dependencyUnavailable(
                "工具输入 Schema 无法编译: " + definition.name(), exception);
        }
    }
}
