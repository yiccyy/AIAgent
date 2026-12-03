package com.aiagent.agent.tool.mcp;

import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.config.properties.AppProperties.McpToolRegistryProperties;
import com.aiagent.agent.common.exception.AgentErrorCode;
import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.config.tool.McpToolDiscoveryScheduler;
import com.aiagent.agent.tool.constant.ToolResultDescriptionConstants;
import com.aiagent.agent.tool.mcp.service.McpToolSchemaHashCalculator;
import com.aiagent.agent.tool.mcp.service.McpToolService;
import com.aiagent.agent.tool.mcp.validation.ToolArgumentSchemaValidator;
import com.aiagent.agent.tool.model.PreparedToolExecution;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolCallValidationResult;
import com.aiagent.agent.tool.model.ToolErrorType;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.model.ToolResultStatus;
import com.aiagent.agent.tool.service.ToolExecutionErrorAnalyzer;
import com.aiagent.agent.tool.service.ToolIdempotencyKeyGenerator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.beans.factory.ObjectProvider;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;
import tools.jackson.databind.ObjectMapper;

/**
 * 验证 MCP 工具执行、错误归一化和有限重试边界。
 */
class McpToolServiceTests {

    private ToolCallProperties toolCallProperties;
    private McpToolService mcpToolClient;
    private McpToolDiscoveryScheduler discoveryScheduler;
    private McpToolRegistryProperties registryProperties;

    @BeforeEach
    void setUp() {
        // 1. 创建零等待的测试配置；2. 组装真实错误分类器和待测试客户端。
        toolCallProperties = new ToolCallProperties();
        toolCallProperties.setRetryInterval(Duration.ZERO);
        registryProperties = new McpToolRegistryProperties();
        registryProperties.setInitialLoadTimeout(Duration.ofSeconds(1));
        discoveryScheduler = new McpToolDiscoveryScheduler(registryProperties, new SimpleMeterRegistry());
        mcpToolClient = createMcpToolService(toolCallProperties);
    }

    @AfterEach
    void tearDown() {
        // 1、等待测试中的工具列表发现任务结束；2、释放专用线程，
        // 避免测试进程残留工作线程。
        discoveryScheduler.close();
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldLoadStructuredMcpToolsFromClient() {
        // 1、模拟已初始化的 MCP 客户端；2、读取原始工具定义；3、验证使用原始工具名。
        ObjectProvider<List<McpSyncClient>> mcpClientsProvider = mock(ObjectProvider.class);
        McpSyncClient mcpClient = mock(McpSyncClient.class);
        McpSchema.Tool mcpTool = McpSchema.Tool.builder().name("service_status").description("测试工具")
            .inputSchema(java.util.Map.of("type", "object")).build();
        when(mcpClientsProvider.getIfAvailable(any())).thenReturn(List.of(mcpClient));
        when(mcpClient.isInitialized()).thenReturn(true);
        when(mcpClient.listTools()).thenReturn(new McpSchema.ListToolsResult(List.of(mcpTool), null));
        McpToolService client = createMcpToolService(mcpClientsProvider, toolCallProperties);

        List<com.aiagent.agent.tool.model.ToolDefinition> mcpTools = client.discoverTools();

        assertThat(mcpTools).singleElement().extracting(com.aiagent.agent.tool.model.ToolDefinition::name)
            .isEqualTo("service_status");
        verify(mcpClient).listTools();
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldReuseLocalToolSnapshotAcrossTasks() {
        // 1、准备一个可用 MCP 工具列表；2、连续模拟两个任务读取工具；
        // 3、验证第二次命中本地快照。
        ObjectProvider<List<McpSyncClient>> mcpClientsProvider = mock(ObjectProvider.class);
        McpSyncClient mcpClient = mock(McpSyncClient.class);
        McpSchema.Tool mcpTool = McpSchema.Tool.builder().name("service_status").description("测试工具")
            .inputSchema(java.util.Map.of("type", "object")).build();
        when(mcpClientsProvider.getIfAvailable(any())).thenReturn(List.of(mcpClient));
        when(mcpClient.isInitialized()).thenReturn(true);
        when(mcpClient.listTools()).thenReturn(new McpSchema.ListToolsResult(List.of(mcpTool), null));
        McpToolService client = createMcpToolService(mcpClientsProvider, toolCallProperties);

        StepVerifier.create(client.getAvailableToolsReactive()).expectNextCount(1).verifyComplete();
        StepVerifier.create(client.getAvailableToolsReactive()).expectNextCount(1).verifyComplete();

        verify(mcpClient, times(1)).listTools();
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldSerializeConcurrentInitialLoadsIntoOneDiscoveryCall() {
        // 1、准备并发首次加载；2、让两个任务同时读取工具列表；
        // 3、验证合并刷新请求，避免 MCP 请求击穿。
        ObjectProvider<List<McpSyncClient>> mcpClientsProvider = mock(ObjectProvider.class);
        McpSyncClient mcpClient = mock(McpSyncClient.class);
        McpSchema.Tool mcpTool = McpSchema.Tool.builder().name("service_status").description("测试工具")
            .inputSchema(java.util.Map.of("type", "object")).build();
        when(mcpClientsProvider.getIfAvailable(any())).thenReturn(List.of(mcpClient));
        when(mcpClient.isInitialized()).thenReturn(true);
        when(mcpClient.listTools()).thenReturn(new McpSchema.ListToolsResult(List.of(mcpTool), null));
        McpToolService client = createMcpToolService(mcpClientsProvider, toolCallProperties);

        StepVerifier.create(Flux.merge(client.getAvailableToolsReactive(), client.getAvailableToolsReactive()))
            .expectNextCount(2).verifyComplete();

        verify(mcpClient, times(1)).listTools();
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldKeepLastKnownSnapshotWhenBackgroundRefreshFails() {
        // 1、先加载成功快照；2、模拟后台刷新失败；
        // 3、验证新任务仍能使用最近一次成功快照。
        ObjectProvider<List<McpSyncClient>> mcpClientsProvider = mock(ObjectProvider.class);
        McpSyncClient mcpClient = mock(McpSyncClient.class);
        McpSchema.Tool mcpTool = McpSchema.Tool.builder().name("service_status").description("测试工具")
            .inputSchema(java.util.Map.of("type", "object")).build();
        when(mcpClientsProvider.getIfAvailable(any())).thenReturn(List.of(mcpClient));
        when(mcpClient.isInitialized()).thenReturn(true);
        when(mcpClient.listTools()).thenReturn(new McpSchema.ListToolsResult(List.of(mcpTool), null))
            .thenThrow(new IllegalStateException("MCP 暂时不可用"));
        McpToolService client = createMcpToolService(mcpClientsProvider, toolCallProperties);

        StepVerifier.create(client.getAvailableToolsReactive()).expectNextCount(1).verifyComplete();
        StepVerifier.create(client.refreshToolSnapshotReactive()).expectError(AgentException.class).verify();
        StepVerifier.create(client.getAvailableToolsReactive()).expectNextCount(1).verifyComplete();

        verify(mcpClient, times(2)).listTools();
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldRefreshWhenSnapshotExceedsMaximumStaleTime() {
        // 1、首次加载旧快照；2、将最大陈旧时间设为零；
        // 3、验证下一任务重新读取 MCP 工具列表。
        registryProperties.setMaxStaleTime(Duration.ZERO);
        ObjectProvider<List<McpSyncClient>> mcpClientsProvider = mock(ObjectProvider.class);
        McpSyncClient mcpClient = mock(McpSyncClient.class);
        McpSchema.Tool firstTool = McpSchema.Tool.builder().name("service_status").description("旧工具")
            .inputSchema(java.util.Map.of("type", "object")).build();
        McpSchema.Tool secondTool = McpSchema.Tool.builder().name("service_status_v2").description("新工具")
            .inputSchema(java.util.Map.of("type", "object")).build();
        when(mcpClientsProvider.getIfAvailable(any())).thenReturn(List.of(mcpClient));
        when(mcpClient.isInitialized()).thenReturn(true);
        when(mcpClient.listTools()).thenReturn(new McpSchema.ListToolsResult(List.of(firstTool), null),
            new McpSchema.ListToolsResult(List.of(secondTool), null));
        McpToolService client = createMcpToolService(mcpClientsProvider, toolCallProperties);

        StepVerifier.create(client.getAvailableToolsReactive())
            .assertNext(tools -> assertThat(tools).extracting(tool -> tool.name())
                .containsExactly("service_status"))
            .verifyComplete();
        StepVerifier.create(client.getAvailableToolsReactive())
            .assertNext(tools -> assertThat(tools).extracting(tool -> tool.name())
                .containsExactly("service_status_v2"))
            .verifyComplete();

        verify(mcpClient, times(2)).listTools();
    }

    @Test
    void shouldExecuteToolFromCurrentList() {
        // 1. 创建成功工具；2. 执行一次查询；3. 验证统一成功结果和尝试次数。
        ToolCallback mcpTool = createMcpTool("service_status", arguments -> successEnvelope());

        ToolExecutionResult result = execute(createMcpToolCall("call-1", "service_status", "{}"),
            List.of(mcpTool));

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getStatus()).isEqualTo(ToolResultStatus.SUCCESS);
        assertThat(result.getResult().get("serviceStatus").asText()).isEqualTo("UP");
        assertThat(result.getAttempts()).isEqualTo(1);
        assertThat(result.getErrorType()).isNull();
    }

    @Test
    void shouldRejectUnknownToolWithoutExecutionAttempt() {
        // 1. 请求不存在的工具；2. 不执行任何回调；3. 验证零次尝试错误。
        ToolExecutionResult result = execute(createMcpToolCall("call-2", "missing_tool", "{}"), List.of());

        assertThat(result.getErrorType()).isEqualTo(ToolErrorType.TOOL_NOT_FOUND);
        assertThat(result.getAttempts()).isZero();
        assertThat(result.isRetryable()).isFalse();
    }

    @Test
    void shouldRejectInvalidArgumentsBeforeCallingTool() {
        // 1. 准备非法 JSON 参数；2. 执行调用；3. 验证 MCP 回调没有被触发。
        ToolCallback mcpTool = mock(ToolCallback.class);
        when(mcpTool.getToolDefinition()).thenReturn(createToolDefinition("service_status"));

        ToolExecutionResult result = execute(
            createMcpToolCall("call-3", "service_status", "{invalid"), List.of(mcpTool));

        assertThat(result.getErrorType()).isEqualTo(ToolErrorType.INVALID_ARGUMENTS);
        assertThat(result.getAttempts()).isZero();
        verify(mcpTool, never()).call(any(String.class));
    }

    @Test
    void shouldValidateArgumentsAgainstCurrentToolSchemaBeforeExecution() {
        // 1、为 RAG 工具声明 topK 范围；2、提交越界参数；
        // 3、验证调用在进入工具线程前被拒绝。
        ToolCallback mcpTool = mock(ToolCallback.class);
        ToolDefinition definition = ToolDefinition.builder().name("rag.search_knowledge").description("RAG")
            .inputSchema("{\"type\":\"object\",\"properties\":{\"topK\":{\"type\":\"integer\","
                + "\"minimum\":1,\"maximum\":3}},\"required\":[\"topK\"],\"additionalProperties\":false}")
            .build();
        when(mcpTool.getToolDefinition()).thenReturn(definition);

        ToolExecutionResult result = execute(
            createMcpToolCall("call-schema", "rag.search_knowledge", "{\"topK\":4}"), List.of(mcpTool));

        assertThat(result.getStatus()).isEqualTo(ToolResultStatus.REJECTED);
        assertThat(result.getErrorType()).isEqualTo(ToolErrorType.INVALID_ARGUMENTS);
        assertThat(result.getAttempts()).isZero();
        verify(mcpTool, never()).call(any(String.class));
    }

    @Test
    void shouldDistinguishSuccessNoDataAndRemoteFailure() {
        // 1、分别返回无数据和明确失败信封；2、执行工具；
        // 3、验证状态语义不依赖 description 猜测。
        ToolCallback noDataTool = createMcpTool("empty_search", arguments ->
            "{\"status\":\"SUCCESS_NO_DATA\",\"description\":\"没有数据\",\"result\":{}}");
        ToolCallback failedTool = createMcpTool("failed_search", arguments ->
            "{\"status\":\"FAILED\",\"description\":\"检索执行失败\",\"result\":null}");

        ToolExecutionResult noData = execute(
            createMcpToolCall("call-no-data", "empty_search", "{}"), List.of(noDataTool, failedTool));
        ToolExecutionResult failed = execute(
            createMcpToolCall("call-failed", "failed_search", "{}"), List.of(noDataTool, failedTool));

        assertThat(noData.getStatus()).isEqualTo(ToolResultStatus.SUCCESS_NO_DATA);
        assertThat(noData.isSuccess()).isTrue();
        assertThat(failed.getStatus()).isEqualTo(ToolResultStatus.FAILED);
        assertThat(failed.getErrorType()).isEqualTo(ToolErrorType.TOOL_EXECUTION_ERROR);
    }

    @Test
    void shouldAcceptNoDataResultWithQueryMetadata() {
        // 1、无命中结果保留查询元数据；2、执行工具协议解析；
        // 3、验证 Harness 不把可调整关键词的正常无数据误判为工具失败。
        ToolCallback noDataTool = createMcpTool("search_code", arguments ->
            "{\"status\":\"SUCCESS_NO_DATA\",\"description\":\"没有数据\","
                + "\"result\":{\"query\":\"SeasonData assemble\",\"totalMatches\":0}}");

        ToolExecutionResult result = execute(
            createMcpToolCall("call-no-data-metadata", "search_code", "{}"), List.of(noDataTool));

        assertThat(result.getStatus()).isEqualTo(ToolResultStatus.SUCCESS_NO_DATA);
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getResult().path("query").asText()).isEqualTo("SeasonData assemble");
    }

    @Test
    void shouldRejectContradictoryStructuredResult() {
        // 1、工具声明成功但返回 null；2、执行协议校验；
        // 3、按无效结果失败，避免模型误判成功。
        ToolCallback mcpTool = createMcpTool("invalid_result", arguments ->
            "{\"status\":\"SUCCESS\",\"description\":\"成功\",\"result\":null}");

        ToolExecutionResult result = execute(
            createMcpToolCall("call-invalid-result", "invalid_result", "{}"), List.of(mcpTool));

        assertThat(result.getStatus()).isEqualTo(ToolResultStatus.FAILED);
        assertThat(result.getErrorType()).isEqualTo(ToolErrorType.INVALID_RESULT);
    }

    @Test
    void shouldPrepareEntireBatchBeforeExecutingAnyTool() {
        // 1、同时准备合法、非法参数和未知工具；2、完成整批前置校验；
        // 3、验证准备阶段没有触发任何外部调用。
        AtomicInteger executions = new AtomicInteger();
        ToolCallback mcpTool = createMcpTool("service_status", arguments -> {
            executions.incrementAndGet();
            return "{}";
        });
        List<ToolCallValidationResult> decisions = List.of(
            ToolCallValidationResult.allowed(createMcpToolCall("call-1", "service_status", "{}")),
            ToolCallValidationResult.allowed(createMcpToolCall("call-2", "service_status", "{invalid")),
            ToolCallValidationResult.allowed(createMcpToolCall("call-3", "missing_tool", "{}")));

        List<PreparedToolExecution> preparedExecutions =
            mcpToolClient.prepareExecutions(decisions, List.of(mcpTool));

        assertThat(preparedExecutions).extracting(PreparedToolExecution::isExecutable)
            .containsExactly(true, false, false);
        assertThat(preparedExecutions).extracting(PreparedToolExecution::rejectionType)
            .containsExactly(null, ToolErrorType.INVALID_ARGUMENTS, ToolErrorType.TOOL_NOT_FOUND);
        assertThat(executions).hasValue(0);
    }

    @Test
    void shouldAcceptResultAboveModelPreviewLimitAndRejectOnlyAboveRawSafetyLimit() {
        // 1、构造超过模型展示上限的合法结果；2、构造超过原始安全上限的响应；
        // 3、验证前者正常进入后续快照流程，只拒绝真正异常的大响应。
        toolCallProperties.setMaxResultCharacters(1024);
        toolCallProperties.setMaxRawResultBytes(65536);
        ToolCallback previewTool = createMcpTool("preview_query", arguments -> largeSuccessEnvelope(2048));
        ToolCallback oversizedTool = createMcpTool("large_query", arguments -> largeSuccessEnvelope(65536));

        ToolExecutionResult previewResult = execute(
            createMcpToolCall("call-4", "preview_query", "{}"), List.of(previewTool, oversizedTool));
        ToolExecutionResult oversizedResult = execute(
            createMcpToolCall("call-5", "large_query", "{}"), List.of(previewTool, oversizedTool));

        assertThat(previewResult.isSuccess()).isTrue();
        assertThat(previewResult.getResult().path("content").asText()).hasSize(2048);
        assertThat(oversizedResult.getErrorType()).isEqualTo(ToolErrorType.RESULT_TOO_LARGE);
        assertThat(oversizedResult.getAttempts()).isEqualTo(1);
    }

    @Test
    void shouldRejectEmptyResultWithoutRetry() {
        // 1、构造空工具结果；2、执行调用；3、验证空结果被明确拒绝且不重试。
        ToolCallback emptyTool = createMcpTool("empty_query", arguments -> " ");

        ToolExecutionResult result = execute(
            createMcpToolCall("call-empty", "empty_query", "{}"), List.of(emptyTool));

        assertThat(result.getErrorType()).isEqualTo(ToolErrorType.EMPTY_RESULT);
        assertThat(result.getAttempts()).isEqualTo(1);
    }

    @Test
    void shouldNotRetryMcpBusinessError() {
        // 1. 模拟 Spring AI 包装的 MCP 业务错误；2. 执行查询；3. 验证错误回填且不重试。
        AtomicInteger executions = new AtomicInteger();
        ToolDefinition definition = createToolDefinition("service_status");
        ToolCallback mcpTool = createMcpTool("service_status", arguments -> {
            executions.incrementAndGet();
            throw new ToolExecutionException(definition, new IllegalStateException("业务状态不允许查询"));
        });

        ToolExecutionResult result = execute(
            createMcpToolCall("call-6", "service_status", "{}"), List.of(mcpTool));

        assertThat(result.getErrorType()).isEqualTo(ToolErrorType.TOOL_EXECUTION_ERROR);
        assertThat(result.getDescription()).isEqualTo(ToolResultDescriptionConstants.TOOL_EXECUTION_ERROR);
        assertThat(result.isRetryable()).isFalse();
        assertThat(executions).hasValue(1);
    }

    @Test
    void shouldRetryTimeoutAndReturnSecondSuccess() {
        // 1. 首次调用模拟超时；2. 第二次返回成功；3. 验证逻辑调用只产生两次物理尝试。
        AtomicInteger executions = new AtomicInteger();
        ToolCallback mcpTool = createMcpTool("service_status", arguments -> {
            if (executions.incrementAndGet() == 1) {
                throw new CompletionException(new TimeoutException("query timeout"));
            }
            return successEnvelope();
        });

        ToolExecutionResult result = execute(
            createMcpToolCall("call-7", "service_status", "{}"), List.of(mcpTool));

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getAttempts()).isEqualTo(2);
        assertThat(executions).hasValue(2);
    }

    @Test
    void shouldSendSameIdempotencyKeyOnEveryAttempt() {
        // 1、首次收到远端 UNKNOWN；2、使用同一幂等键再次调用；3、确认结果成功。
        AtomicInteger attempts = new AtomicInteger();
        AtomicReference<Map<String, Object>> firstContext = new AtomicReference<>();
        ToolCall toolCall = createMcpToolCall("call-id", "service_status", "{}");
        PreparedToolExecution execution = PreparedToolExecution.executable(toolCall, (arguments, context) -> {
            if (attempts.incrementAndGet() == 1) {
                firstContext.set(context);
                return "{\"status\":\"UNKNOWN\",\"description\":\"结果未确认\",\"result\":null}";
            }
            assertThat(context).isEqualTo(firstContext.get());
            return successEnvelope();
        }, "{}", "schema-hash");

        ToolExecutionResult result = mcpToolClient.executeTool("task-1", execution);

        assertThat(result.isSuccess()).isTrue();
        assertThat(attempts).hasValue(2);
        assertThat(firstContext.get().get("idempotencyKey"))
            .isEqualTo(ToolIdempotencyKeyGenerator.generate("task-1", "call-id"));
    }

    @Test
    void shouldReturnRetryableErrorAfterTimeoutAttemptsAreExhausted() {
        // 1. 每次调用都模拟超时；2. 用尽重试次数；3. 验证最终错误和尝试次数。
        AtomicInteger executions = new AtomicInteger();
        ToolCallback mcpTool = createMcpTool("service_status", arguments -> {
            executions.incrementAndGet();
            throw new CompletionException(new TimeoutException("query timeout"));
        });

        ToolExecutionResult result = execute(
            createMcpToolCall("call-8", "service_status", "{}"), List.of(mcpTool));

        assertThat(result.getErrorType()).isEqualTo(ToolErrorType.TIMEOUT);
        assertThat(result.isRetryable()).isFalse();
        assertThat(result.getAttempts()).isEqualTo(2);
        assertThat(executions).hasValue(2);
    }

    @Test
    void shouldNotExposeBusinessErrorDetailsToModel() {
        // 1、模拟包含超长信息的业务错误；2、执行查询；
        // 3、验证模型只看到固定安全描述。
        toolCallProperties.setMaxErrorMessageCharacters(128);
        ToolDefinition definition = createToolDefinition("service_status");
        ToolCallback mcpTool = createMcpTool("service_status", arguments -> {
            throw new ToolExecutionException(definition, new IllegalStateException("敏感错误".repeat(100)));
        });

        ToolExecutionResult result = execute(
            createMcpToolCall("call-9", "service_status", "{}"), List.of(mcpTool));

        assertThat(result.getDescription()).isEqualTo(ToolResultDescriptionConstants.TOOL_EXECUTION_ERROR);
    }

    @Test
    void shouldRejectDuplicateToolNames() {
        // 1. 创建同名 MCP 工具；2. 建立工具索引；3. 验证名称冲突被拒绝。
        ToolCallback firstMcpTool = createMcpTool("service_status", arguments -> "{}");
        ToolCallback secondMcpTool = createMcpTool("service_status", arguments -> "{}");

        assertThatThrownBy(() -> execute(
            createMcpToolCall("call-10", "service_status", "{}"),
            List.of(firstMcpTool, secondMcpTool)))
            .isInstanceOf(AgentException.class)
            .extracting(exception -> ((AgentException) exception).getErrorCode())
            .isEqualTo(AgentErrorCode.DEPENDENCY_UNAVAILABLE);
    }

    /**
     * 执行步骤：1、补充固定任务 ID；2、委托待测试客户端执行单个调用。
     */
    private ToolExecutionResult execute(ToolCall toolCall, List<ToolCallback> mcpTools) {
        List<PreparedToolExecution> executions = mcpToolClient.prepareExecutions(
            List.of(ToolCallValidationResult.allowed(toolCall)), mcpTools);
        return mcpToolClient.executeTool("task-1", executions.get(0));
    }

    @SuppressWarnings("unchecked")
    private McpToolService createMcpToolService(ToolCallProperties properties) {
        // 1. 创建空 MCP 依赖提供器；2. 组装只用于工具执行测试的客户端。
        ObjectProvider<List<McpSyncClient>> mcpClientsProvider = mock(ObjectProvider.class);
        return createMcpToolService(mcpClientsProvider, properties);
    }

    private McpToolService createMcpToolService(ObjectProvider<List<McpSyncClient>> mcpClientsProvider,
        ToolCallProperties properties) {
        // 1、创建 JSON 组件和错误分析器；2、组装 MCP 客户端。
        ObjectMapper objectMapper = new ObjectMapper();
        ToolExecutionErrorAnalyzer errorAnalyzer = new ToolExecutionErrorAnalyzer(properties);
        return new McpToolService(mcpClientsProvider, properties, errorAnalyzer, objectMapper,
            new McpToolSchemaHashCalculator(objectMapper), new ToolArgumentSchemaValidator(objectMapper),
            discoveryScheduler, registryProperties, new SimpleMeterRegistry());
    }

    private ToolCall createMcpToolCall(String callId, String toolName, String arguments) {
        // 1. 接收调用标识、工具名和参数；2. 构造 MCP 工具调用。
        return new ToolCall(callId, "function", toolName, arguments);
    }

    private ToolCallback createMcpTool(String name, Function<String, String> executor) {
        // 1. 构造 MCP 工具定义；2. 包装测试执行函数；3. 返回完整工具回调。
        ToolDefinition definition = createToolDefinition(name);
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                // 1. 读取测试工具定义；2. 返回给模型工具列表。
                return definition;
            }

            @Override
            public String call(String arguments) {
                // 1. 接收模型参数；2. 委托测试函数模拟 MCP 工具执行。
                return executor.apply(arguments);
            }
        };
    }

    private ToolDefinition createToolDefinition(String name) {
        // 1. 接收工具名称；2. 构造最小测试工具定义。
        return ToolDefinition.builder().name(name).description("测试工具")
            .inputSchema("{\"type\":\"object\"}").build();
    }

    /** 1、构造模型协议三字段；2、提供非空结构化业务结果。 */
    private String successEnvelope() {
        return "{\"status\":\"SUCCESS\",\"description\":\"工具执行成功\","
            + "\"result\":{\"serviceStatus\":\"UP\"}}";
    }

    /** 构造指定正文长度的合法 MCP 结果，用于区分模型展示上限和原始安全上限。 */
    private String largeSuccessEnvelope(int contentLength) {
        return "{\"status\":\"SUCCESS\",\"description\":\"工具执行成功\","
            + "\"result\":{\"content\":\"" + "x".repeat(contentLength) + "\"}}";
    }
}
