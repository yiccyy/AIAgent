package com.aiagent.mcp;

import com.aiagent.mcp.tool.service.McpToolPublicationService;
import com.aiagent.mcp.tool.service.McpToolSchemaHashService;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 验证 MCP 模块能够独立装配 Spring 上下文。
 */
@SpringBootTest(properties = {
    "app.sandbox-client.auth-token=test-token",
    "spring.datasource.url=jdbc:h2:mem:mcp_tool_test;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.datasource.driver-class-name=org.h2.Driver",
    "spring.datasource.username=sa",
    "spring.datasource.password="
})
class McpServerApplicationTests {

    @Autowired
    private McpToolSchemaHashService schemaHashService;
    @Autowired
    private McpToolPublicationService publicationService;
    @Autowired
    private ObjectMapper objectMapper;

    /** 每个测试恢复本地默认发布分组，避免动态发布测试之间互相污染。 */
    @BeforeEach
    void restoreDefaultPublicationGroups() {
        publicationService.refresh(Set.of("stable", "sandbox", "source-code"));
    }

    @Test
    void contextLoads() {
        // 1、启动完整上下文；2、初始化显式工具列表；
        // 3、验证工具定义和 stable 发布结果一致。
        assertThat(schemaHashService.snapshot()).containsKeys(
            "rag.search_knowledge", "findServiceEntry", "mcp_service_echo",
            "getCurrentTime", "calculateTimeRange");
        assertThat(publicationService.initialSpecifications())
            .extracting(specification -> specification.tool().name())
            .contains("getCurrentTime", "calculateTimeRange");
    }

    @Test
    void shouldExposePythonMockToolSetThroughStreamableMcp() {
        // 1、读取 Streamable MCP 注册列表；2、核对 Python 工具名；
        // 3、确保迁移没有遗漏业务能力。
        Set<String> toolNames = publicationService.initialSpecifications().stream()
            .map(specification -> specification.tool().name()).collect(java.util.stream.Collectors.toSet());

        assertThat(toolNames).containsExactlyInAnyOrder(
            "rag.search_knowledge", "findServiceEntry", "getCurrentTime", "calculateTimeRange",
            "query_log", "query_trace_id_by_condition", "query_app_list_by_tracelog", "query_log_list_by_tracelog",
            "query_navigator_rate_limit_rules", "query_redis_cluster_by_app_id", "query_redis_value_by_redis_key",
            "query_moni", "query_moni_http", "query_service_release_history", "query_paladin_config",
            "sandbox.execute_python", "search_code", "read_code_file");
    }

    @Test
    void shouldExposeGrayToolAfterAllInstancesAreUpgraded() {
        // 1、验证新代码上线但 gray 未开放时工具不可见；2、开放 gray；
        // 3、验证回收 gray 后恢复稳定列表。
        assertThat(toolNames()).doesNotContain("mcp_service_echo");

        try {
            publicationService.refresh(Set.of("stable", "gray"));
            assertThat(toolNames()).contains("mcp_service_echo");

            // 下一次代码发布将工具分组改为 stable，此处收敛配置，模拟最终稳定状态。
            publicationService.refresh(Set.of("stable"));
            assertThat(toolNames()).doesNotContain("mcp_service_echo");
        } finally {
            // 测试结束时恢复默认发布状态，避免同一 Spring 上下文中的其他测试互相影响。
            publicationService.refresh(Set.of("stable"));
        }
    }

    @Test
    void shouldGenerateInputSchemaFromToolRequestTypes() throws Exception {
        // 1、读取统一工厂生成的 Schema；2、检查字段约束；
        // 3、确保类型化请求没有丢失工具协议边界。
        JsonNode ragSchema = schemaOf("rag.search_knowledge");
        JsonNode timeRangeSchema = schemaOf("calculateTimeRange");
        JsonNode logSchema = schemaOf("query_log");
        JsonNode moniSchema = schemaOf("query_moni");
        JsonNode searchCodeSchema = schemaOf("search_code");
        JsonNode readCodeSchema = schemaOf("read_code_file");

        assertThat(ragSchema.at("/properties/query/maxLength").asInt()).isEqualTo(2000);
        assertThat(ragSchema.at("/properties/topK/maximum").asInt()).isEqualTo(3);
        assertThat(ragSchema.at("/required").toString()).contains("query")
            .doesNotContain("knowledgeBaseId");
        assertThat(ragSchema.at("/properties/knowledgeBaseId").isMissingNode()).isTrue();
        assertThat(ragSchema.at("/required").toString()).doesNotContain("topK");
        assertThat(ragSchema.at("/additionalProperties").asBoolean()).isFalse();
        assertThat(timeRangeSchema.at("/properties/lookbackMinutes/maximum").asInt()).isEqualTo(10_080);
        assertThat(timeRangeSchema.at("/properties/endTime/format").asText()).isEqualTo("date-time");
        assertThat(logSchema.at("/properties/app_id").isObject()).isTrue();
        assertThat(logSchema.at("/properties/from_time").isObject()).isTrue();
        assertThat(logSchema.at("/required").toString()).contains("query", "app_id", "from_time", "to_time")
            .doesNotContain("page_size");
        assertThat(moniSchema.at("/required").toString()).contains("start_time", "end_time", "app_id")
            .doesNotContain("groupBy", "code", "cluster");
        assertThat(searchCodeSchema.at("/required").toString())
            .contains("app_id", "commit_id", "query").doesNotContain("path", "maximum_results");
        assertThat(searchCodeSchema.at("/properties/maximum_results/maximum").asInt()).isEqualTo(50);
        assertThat(readCodeSchema.at("/required").toString())
            .contains("app_id", "commit_id", "file_path").doesNotContain("start_line", "end_line");
    }

    @Test
    void shouldConvertArgumentsAndExecuteToolThroughSpecification() {
        // 1、使用生成的 Schema 哈希组装 MCP 请求；2、由工厂转换类型化参数；
        // 3、验证工具经过统一执行入口后返回结构化结果。
        String toolName = "getCurrentTime";
        McpSchema.CallToolRequest request = McpSchema.CallToolRequest.builder().name(toolName)
            .arguments(Map.of("timeZone", "UTC"))
            .meta(metadata(toolName))
            .build();

        McpSchema.CallToolResult result = requiredSpecification(toolName).callHandler().apply(null, request);

        assertThat(result.isError()).isFalse();
        Map<?, ?> structuredContent = (Map<?, ?>) result.structuredContent();
        assertThat(structuredContent.get("status")).isEqualTo("SUCCESS");
        Map<?, ?> toolResult = (Map<?, ?>) structuredContent.get("result");
        assertThat(toolResult.get("timeZone")).isEqualTo("UTC");
    }

    @Test
    void shouldRejectToolCallWithoutIdempotencyKey() {
        // 1、提交缺少系统幂等键的工具请求；2、在进入工具业务前拒绝执行。
        String toolName = "getCurrentTime";
        McpSchema.CallToolRequest request = McpSchema.CallToolRequest.builder().name(toolName)
            .arguments(Map.of("timeZone", "UTC"))
            .meta(Map.of("expectedSchemaHash", schemaHashService.snapshot().get(toolName),
                "tenantId", "tenant", "userId", "alice")).build();

        McpSchema.CallToolResult result = requiredSpecification(toolName).callHandler().apply(null, request);

        assertThat(result.isError()).isTrue();
        assertThat(((Map<?, ?>) result.structuredContent()).get("status")).isEqualTo("REJECTED");
    }

    @Test
    void shouldReturnStoredResultWhenToolSchemaChangesAfterExecution() {
        // 1、执行并保存结果；2、模拟重试时工具定义哈希变化；3、返回原结果而不重新执行。
        String toolName = "getCurrentTime";
        String key = java.util.UUID.randomUUID().toString().replace("-", "")
            + java.util.UUID.randomUUID().toString().replace("-", "");
        McpSchema.CallToolRequest first = McpSchema.CallToolRequest.builder().name(toolName)
            .arguments(Map.of("timeZone", "UTC"))
            .meta(Map.of("expectedSchemaHash", schemaHashService.snapshot().get(toolName),
                "idempotencyKey", key, "tenantId", "tenant", "userId", "alice")).build();
        McpSchema.CallToolRequest retry = McpSchema.CallToolRequest.builder().name(toolName)
            .arguments(Map.of("timeZone", "UTC"))
            .meta(Map.of("expectedSchemaHash", "older-schema", "idempotencyKey", key,
                "tenantId", "tenant", "userId", "alice")).build();

        McpSchema.CallToolResult original = requiredSpecification(toolName).callHandler().apply(null, first);
        McpSchema.CallToolResult repeated = requiredSpecification(toolName).callHandler().apply(null, retry);

        assertThat(repeated.structuredContent()).isEqualTo(original.structuredContent());
    }

    @Test
    void shouldCompleteReleaseSearchAndReadCodeJourney() {
        // 1、查询运行版本；2、使用日志关键词定位代码；3、读取命中方法片段。
        JsonNode release = callTool("query_service_release_history", Map.of(
            "app_id", "open.bangumi.view-gateway", "env", "uat", "color", "baseline",
            "from_time", "now-1h", "to_time", "now"));
        JsonNode deployment = release.at("/result/data/deployments/0");
        String commitId = deployment.path("commitId").asText();
        assertThat(commitId).hasSize(40);

        JsonNode search = callTool("search_code", Map.of(
            "app_id", "open.bangumi.view-gateway", "commit_id", commitId,
            "query", "baseline view assembler failed after release"));
        JsonNode match = search.at("/result/matches/0");
        assertThat(match.path("filePath").asText()).endsWith("ViewSeasonV2Service.java");

        JsonNode read = callTool("read_code_file", Map.of(
            "app_id", "open.bangumi.view-gateway", "commit_id", commitId,
            "file_path", match.path("filePath").asText(), "start_line", 20, "end_line", 31));
        assertThat(read.at("/result/content").asText())
            .contains("responseAssembler.assemble", "NullPointerException");
    }

    private JsonNode schemaOf(String toolName) throws Exception {
        McpStatelessServerFeatures.SyncToolSpecification specification = requiredSpecification(toolName);
        return objectMapper.readTree(objectMapper.writeValueAsString(specification.tool().inputSchema()));
    }

    /** 通过真实 MCP Specification 调用工具，并转换成与模型接收内容一致的 JSON。 */
    private JsonNode callTool(String toolName, Map<String, Object> arguments) {
        McpSchema.CallToolRequest request = createCallToolRequest(toolName, arguments);
        McpSchema.CallToolResult result = requiredSpecification(toolName).callHandler().apply(null, request);
        assertThat(result.isError()).isFalse();
        return objectMapper.valueToTree(result.structuredContent());
    }

    private McpSchema.CallToolRequest createCallToolRequest(String toolName, Map<String, Object> arguments) {
        return McpSchema.CallToolRequest.builder().name(toolName).arguments(arguments)
            .meta(metadata(toolName)).build();
    }

    /** 测试调用也使用真实的系统幂等元数据，每次新调用分配独立键。 */
    private Map<String, Object> metadata(String toolName) {
        String key = java.util.UUID.randomUUID().toString().replace("-", "")
            + java.util.UUID.randomUUID().toString().replace("-", "");
        return Map.of("expectedSchemaHash", schemaHashService.snapshot().get(toolName),
            "idempotencyKey", key, "tenantId", "tenant", "userId", "alice");
    }

    /** 读取当前发布服务实际暴露的工具名称，统一测试 tools/list 的可见性。 */
    private Set<String> toolNames() {
        return publicationService.initialSpecifications().stream()
            .map(specification -> specification.tool().name()).collect(java.util.stream.Collectors.toSet());
    }

    private McpStatelessServerFeatures.SyncToolSpecification requiredSpecification(String toolName) {
        return publicationService.initialSpecifications().stream()
            .filter(item -> toolName.equals(item.tool().name())).findFirst().orElseThrow();
    }
}
