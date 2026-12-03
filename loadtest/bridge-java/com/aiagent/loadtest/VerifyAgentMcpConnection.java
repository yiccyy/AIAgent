package com.aiagent.loadtest;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.properties.AppProperties.McpToolRegistryProperties;
import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.config.properties.PermissionExecutionProperties;
import com.aiagent.agent.config.tool.McpToolDiscoveryScheduler;
import com.aiagent.agent.permission.CompanyPermissionClient;
import com.aiagent.agent.permission.PermissionExecutor;
import com.aiagent.agent.permission.PermissionSetCache;
import com.aiagent.agent.permission.ToolPermissionService;
import com.aiagent.agent.permission.ToolServiceScopeResolver;
import com.aiagent.agent.tool.mcp.service.McpToolSchemaHashCalculator;
import com.aiagent.agent.tool.mcp.service.McpToolService;
import com.aiagent.agent.tool.mcp.validation.ToolArgumentSchemaValidator;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolCallValidationResult;
import com.aiagent.agent.tool.model.ToolResultStatus;
import com.aiagent.agent.tool.service.ToolExecutionErrorAnalyzer;
import com.aiagent.mcp.McpServerApplication;
import com.aiagent.mcp.client.DevopsMockDataService;
import com.aiagent.mcp.mocklog.MockLogStore;
import com.aiagent.mcp.tool.service.McpToolPublicationService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import tools.jackson.databind.ObjectMapper;

/** 以明确的进程内 MCP 传输替身连接真实 Agent 客户端和服务端，校验跨模块契约。 */
public final class VerifyAgentMcpConnection {

    private VerifyAgentMcpConnection() {
    }

    /** 保留真实发现、Schema、授权、幂等、SQL 查询和结果转换；不连接模型或监听端口。 */
    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            throw new IllegalArgumentException("需要只读索引库路径和新的结果文件路径");
        }
        Path output = Path.of(args[1]).toAbsolutePath();
        if (Files.exists(output)) {
            throw new IllegalArgumentException("结果文件已存在，拒绝覆盖");
        }
        try (var context = new SpringApplicationBuilder(McpServerApplication.class).web(WebApplicationType.NONE)
            .run("--spring.ai.mcp.client.enabled=false", "--spring.datasource.url=jdbc:h2:mem:agent_mcp_bridge;MODE=MySQL",
                "--spring.datasource.driver-class-name=org.h2.Driver", "--spring.datasource.username=sa",
                "--spring.datasource.password=", "--app.sandbox-client.auth-token=preparation-only-token",
                "--app.mock-log.enabled=true", "--app.mock-log.database-path=" + Path.of(args[0]).toAbsolutePath())) {
            var publication = context.getBean(McpToolPublicationService.class);
            MockLogStore indexed = spy(context.getBean(MockLogStore.class));
            context.getBean(DevopsMockDataService.class).setMockLogStore(indexed);
            var specifications = publication.initialSpecifications();
            McpSyncClient transport = mock(McpSyncClient.class);
            when(transport.isInitialized()).thenReturn(true);
            when(transport.listTools()).thenReturn(new McpSchema.ListToolsResult(
                specifications.stream().map(item -> item.tool()).toList(), null));
            when(transport.callTool(any(McpSchema.CallToolRequest.class))).thenAnswer(invocation -> {
                McpSchema.CallToolRequest request = invocation.getArgument(0);
                return specifications.stream().filter(item -> item.tool().name().equals(request.name()))
                    .findFirst().orElseThrow().callHandler().apply(null, request);
            });
            ObjectProvider<List<McpSyncClient>> provider = mock(ObjectProvider.class);
            when(provider.getIfAvailable(any())).thenReturn(List.of(transport));
            ObjectMapper mapper = new ObjectMapper();
            var registry = new SimpleMeterRegistry();
            var policies = new ToolCallProperties();
            policies.setMaxAttemptsPerCall(1);
            var discoveryProperties = new McpToolRegistryProperties();
            try (var discovery = new McpToolDiscoveryScheduler(discoveryProperties, registry);
                var permissionExecutor = new PermissionExecutor(new PermissionExecutionProperties(), registry)) {
                var service = new McpToolService(provider, policies, new ToolExecutionErrorAnalyzer(policies), mapper,
                    new McpToolSchemaHashCalculator(mapper), new ToolArgumentSchemaValidator(mapper), discovery,
                    discoveryProperties, registry);
                String app = "open.bangumi.view-gateway";
                UserRequestContext user = new UserRequestContext("preparation-tenant", "allowed-user");
                PermissionSetCache cache = mock(PermissionSetCache.class);
                when(cache.containsAll(user, Set.of(app))).thenReturn(true);
                var permissions = new ToolPermissionService(permissionExecutor,
                    new ToolServiceScopeResolver(mock(CompanyPermissionClient.class)), cache, mapper, registry);
                if (service.listAvailableTools().stream().noneMatch(tool -> "query_log".equals(tool.name()))) {
                    throw new IllegalStateException("Agent 没有发现真实 MCP 日志工具");
                }
                ToolCall call = new ToolCall("preparation-call", "function", "query_log", mapper.writeValueAsString(
                    Map.of("query", "log.msg ~ 'request completed'", "app_id", app, "env", "uat",
                        "from_time", "now-1h", "to_time", "now", "page_size", 2)));
                var prepared = service.prepareExecutions(List.of(ToolCallValidationResult.allowed(call)));
                var allowed = permissions.authorize(user, prepared).get(0);
                var first = service.executeTool("preparation-task", allowed);
                var retried = service.executeTool("preparation-task", allowed);
                if (first.getStatus() != ToolResultStatus.SUCCESS || retried.getStatus() != ToolResultStatus.SUCCESS
                    || first.getResult().path("data").path("total").asLong() < 1000
                    || !first.getResult().equals(retried.getResult())) {
                    throw new IllegalStateException("Agent→MCP 查询、身份或幂等契约校验失败: " + first.getStatus());
                }
                var denied = permissions.authorize(new UserRequestContext("preparation-tenant", "denied-user"),
                    prepared).get(0);
                if (service.executeTool("denied-task", denied).getStatus() != ToolResultStatus.REJECTED) {
                    throw new IllegalStateException("未授权的工具调用没有被拒绝");
                }
                verify(transport, times(2)).callTool(any(McpSchema.CallToolRequest.class));
                verify(indexed, times(1)).queryLogs(anyString(), anyString(), anyString(), anyString(),
                    anyString(), anyInt(), anyInt());
                Map<String, Object> report = Map.of("verification", "PASS", "transport", "in_process_mcp_client_stub",
                    "real_agent_client", true, "real_registered_mcp_handlers", true, "real_indexed_logs", true,
                    "trusted_identity_verified", true, "idempotent_result_verified", true,
                    "denied_before_mcp_call", true, "real_model_calls", 0, "load_test_started", false);
                Files.createDirectories(output.getParent());
                Files.writeString(output, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(report) + "\n");
                System.out.println(mapper.writeValueAsString(report));
            }
        }
    }
}
