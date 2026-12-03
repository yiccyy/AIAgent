package com.aiagent.mcp.mocklog;

import static org.assertj.core.api.Assertions.assertThat;

import com.aiagent.mcp.tool.service.McpToolPublicationService;
import com.aiagent.mcp.tool.service.McpToolSchemaHashService;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 显式指定已准备的大库时，验收真实 Spring 装配、MCP 协议入口、持久化与代码读取闭环。 */
@EnabledIfSystemProperty(named = "aiagent.mock.log.database", matches = ".+")
@SpringBootTest(properties = {
    "app.sandbox-client.auth-token=test-token",
    "app.mock-log.enabled=true",
    "app.mock-log.database-path=${aiagent.mock.log.database}",
    "spring.datasource.url=jdbc:h2:mem:prepared_mcp_tools;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.datasource.driver-class-name=org.h2.Driver",
    "spring.datasource.username=sa",
    "spring.datasource.password="
})
class PreparedLogMcpIntegrationTests {

    @Autowired
    private McpToolPublicationService publication;
    @Autowired
    private McpToolSchemaHashService schemas;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private WebApplicationContext webContext;

    @Test
    void shouldServeMcpJsonRpcThroughRealMvcRoutesWithoutBindingNetworkPort() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(webContext).build();
        var initialized = http(mvc, Map.of("jsonrpc", "2.0", "id", 1, "method", "initialize",
            "params", Map.of("protocolVersion", "2025-06-18", "capabilities", Map.of(),
                "clientInfo", Map.of("name", "preparation", "version", "1"))));
        assertThat(initialized.path("result").path("protocolVersion").asText()).isNotBlank();
        var tools = http(mvc, Map.of("jsonrpc", "2.0", "id", 2, "method", "tools/list", "params", Map.of()));
        assertThat(tools.path("result").path("tools").size()).isGreaterThan(10);
        String name = "query_log";
        Map<String, Object> metadata = Map.of("expectedSchemaHash", schemas.snapshot().get(name),
            "idempotencyKey", UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", ""),
            "tenantId", "test-tenant", "userId", "test-user");
        Map<String, Object> arguments = Map.of("query", "log.msg ~ 'request completed'",
            "app_id", "open.bangumi.view-gateway", "env", "uat", "from_time", "now-1h", "to_time", "now",
            "page_size", 20);
        JsonNode called = http(mvc, Map.of("jsonrpc", "2.0", "id", 3, "method", "tools/call",
            "params", Map.of("name", name, "arguments", arguments, "_meta", metadata)));
        assertThat(called.path("result").path("isError").asBoolean()).isFalse();
        JsonNode envelope = called.path("result").path("structuredContent");
        assertThat(envelope.path("status").asText()).isEqualTo("SUCCESS");
        assertThat(envelope.path("result").path("data").path("total").asLong()).isGreaterThan(1000);
        assertThat(envelope.path("result").path("data").path("logs").size()).isEqualTo(20);
    }

    /** 通过 DispatcherServlet 的真实路由及序列化处理 MCP 请求，保留物理 TCP 验证的独立状态。 */
    private JsonNode http(MockMvc mvc, Map<String, Object> request) throws Exception {
        MvcResult result = mvc.perform(MockMvcRequestBuilders.post("/api/mcp")
            .contentType("application/json").accept("application/json", "text/event-stream")
            .header("MCP-Protocol-Version", "2025-06-18").content(mapper.writeValueAsBytes(request))).andReturn();
        if (result.getRequest().isAsyncStarted()) {
            result.getAsyncResult(10000);
            result = mvc.perform(MockMvcRequestBuilders.asyncDispatch(result)).andReturn();
        }
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        String response = result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        if (response.stripLeading().startsWith("{")) {
            return mapper.readTree(response);
        }
        for (String line : response.split("\\R")) {
            if (line.startsWith("data:")) {
                return mapper.readTree(line.substring(5).strip());
            }
        }
        throw new IllegalStateException("MCP 路由没有返回 JSON-RPC 响应: " + response);
    }

    @Test
    void shouldQueryHighDensityLogsAndReadCodeThroughRegisteredMcpTools() throws Exception {
        publication.refresh(Set.of("stable", "sandbox", "source-code"));
        String app = "open.bangumi.view-gateway";
        String trace = "839dd2f5-3882-42e4-41cb-911ba7e7bfcd";
        JsonNode logs = call("query_log", Map.of("query", "log.level = 'ERROR'", "app_id", app,
            "env", "uat", "from_time", "now-15m", "to_time", "now", "page_size", 20));
        assertThat(logs.path("result").path("data").path("total").asLong()).isPositive();
        JsonNode traces = call("query_trace_id_by_condition", Map.of("query", "trace_id = '" + trace + "'",
            "app_id", app, "env", "uat", "from_time", "now-15m", "to_time", "now"));
        assertThat(traces.toString()).contains(trace);
        JsonNode traceLogs = call("query_log_list_by_tracelog", Map.of("trace_id", trace));
        assertThat(traceLogs.toString()).contains("episodes=0", "baseline view assembler failed after release");
        JsonNode release = call("query_service_release_history", Map.of("app_id", app, "env", "uat",
            "from_time", "now-15m", "to_time", "now"));
        String commit = release.path("result").path("data").path("deployments").get(0).path("commitId").asText();
        assertThat(commit).hasSize(40);
        JsonNode search = call("search_code", Map.of("app_id", app, "commit_id", commit,
            "query", "firstEpisode.getEpisodeId"));
        String path = search.path("result").path("matches").get(0).path("filePath").asText();
        JsonNode content = call("read_code_file", Map.of("app_id", app, "commit_id", commit,
            "file_path", path, "start_line", 1, "end_line", 21));
        assertThat(content.toString()).contains("firstEpisode.getEpisodeId");
        String manifestPath = System.getProperty("aiagent.mock.log.tool.manifest");
        if (manifestPath != null) {
            var tools = publication.initialSpecifications().stream().map(item -> item.tool()).toList();
            java.nio.file.Files.writeString(java.nio.file.Path.of(manifestPath),
                mapper.writerWithDefaultPrettyPrinter().writeValueAsString(
                    Map.of("tools", tools, "schema_hashes", schemas.snapshot())),
                java.nio.file.StandardOpenOption.CREATE_NEW);
        }
    }

    /** 经过已注册的 MCP 请求转换、Schema 校验和执行记录持久化，不直接调用工具方法。 */
    private JsonNode call(String name, Map<String, Object> arguments) {
        var specification = publication.initialSpecifications().stream()
            .filter(item -> item.tool().name().equals(name)).findFirst().orElseThrow();
        String key = UUID.randomUUID().toString().replace("-", "")
            + UUID.randomUUID().toString().replace("-", "");
        var request = McpSchema.CallToolRequest.builder().name(name).arguments(arguments)
            .meta(Map.of("expectedSchemaHash", schemas.snapshot().get(name), "idempotencyKey", key,
                "tenantId", "test-tenant", "userId", "test-user")).build();
        var result = specification.callHandler().apply(null, request);
        assertThat(result.isError()).as("MCP 工具 %s 的错误结果: %s", name, result.structuredContent()).isFalse();
        JsonNode envelope = mapper.valueToTree(result.structuredContent());
        assertThat(envelope.path("status").asText()).isEqualTo("SUCCESS");
        return envelope;
    }
}
