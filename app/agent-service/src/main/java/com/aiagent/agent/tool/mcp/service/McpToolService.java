package com.aiagent.agent.tool.mcp.service;

import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.config.properties.AppProperties.McpToolRegistryProperties;
import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.config.tool.McpToolDiscoveryScheduler;
import com.aiagent.agent.tool.api.ToolInvocationTarget;
import com.aiagent.agent.tool.mcp.client.McpToolExecutor;
import com.aiagent.agent.tool.mcp.model.McpToolEntry;
import com.aiagent.agent.tool.mcp.model.McpToolRegistrySnapshot;
import com.aiagent.agent.tool.mcp.validation.ToolArgumentSchemaValidator;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolDefinition;
import com.aiagent.agent.tool.model.PreparedToolExecution;
import com.aiagent.agent.tool.model.ToolCallValidationResult;
import com.aiagent.agent.tool.model.ToolErrorType;
import com.aiagent.agent.tool.model.ToolExecutionFailure;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.model.ToolResultStatus;
import com.aiagent.agent.tool.service.ToolExecutionErrorAnalyzer;
import com.aiagent.agent.tool.service.ToolIdempotencyKeyGenerator;
import com.aiagent.agent.observability.HarnessObserved;
import com.aiagent.agent.observability.HarnessLog;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.modelcontextprotocol.client.McpSyncClient;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * MCP 工具服务，负责 MCP 会话初始化、读取工具列表和执行工具调用。
 */
@Component
public class McpToolService {

    private static final String TOOL_REGISTRY_CACHE_KEY = "all-mcp-tools";

    /** 延迟提供 MCP 客户端集合，使 Agent 进程启动不依赖外部工具服务是否可用。 */
    private final ObjectProvider<List<McpSyncClient>> mcpClientsProvider;
    /** 控制模型工具调用预算、远程重试次数和回填模型的结果大小。 */
    private final ToolCallProperties toolCallProperties;
    /** 把不同框架和传输层的异常转换为 Agent 能统一处理的工具错误类型。 */
    private final ToolExecutionErrorAnalyzer toolExecutionErrorAnalyzer;
    /** 统一解析工具参数、结果协议和工具定义，避免不同入口产生不同 JSON 语义。 */
    private final ObjectMapper objectMapper;
    /** 计算 Agent 侧看到的工具定义哈希，用于阻止工具定义不一致的调用。 */
    private final McpToolSchemaHashCalculator schemaHashCalculator;
    /** 按每个工具自己的 inputSchema 校验模型参数，并缓存已编译的校验规则。 */
    private final ToolArgumentSchemaValidator argumentSchemaValidator;
    /** 将工具列表发现从实际工具执行线程池中隔离出来。 */
    private final McpToolDiscoveryScheduler discoveryScheduler;
    /** 控制本地快照刷新、首个任务等待和最大陈旧时间。 */
    private final McpToolRegistryProperties registryProperties;
    /** 防止并发任务在本地工具列表失效时同时请求 MCP 工具列表。 */
    private final AtomicReference<Mono<McpToolRegistrySnapshot>> refreshingToolList = new AtomicReference<>();
    /** 保存全部已配置 MCP 客户端的原子工具快照，不缓存单个工具业务结果。 */
    private final Cache<String, McpToolRegistrySnapshot> toolRegistryCache = Caffeine.newBuilder()
        .maximumSize(1)
        .recordStats()
        .build();
    private final Counter cacheHitCounter;
    private final Counter cacheMissCounter;
    private final Counter refreshSuccessCounter;
    private final Counter refreshFailureCounter;
    private final Counter staleSnapshotCounter;
    private final Clock clock;

    /** 通过显式构造器注册工具注册表指标，避免指标对象在测试和生产中重复创建。 */
    @org.springframework.beans.factory.annotation.Autowired
    public McpToolService(ObjectProvider<List<McpSyncClient>> mcpClientsProvider,
        ToolCallProperties toolCallProperties, ToolExecutionErrorAnalyzer toolExecutionErrorAnalyzer,
        ObjectMapper objectMapper, McpToolSchemaHashCalculator schemaHashCalculator,
        ToolArgumentSchemaValidator argumentSchemaValidator, McpToolDiscoveryScheduler discoveryScheduler,
        McpToolRegistryProperties registryProperties, MeterRegistry meterRegistry, Clock clock) {
        this.mcpClientsProvider = mcpClientsProvider;
        this.toolCallProperties = toolCallProperties;
        this.toolExecutionErrorAnalyzer = toolExecutionErrorAnalyzer;
        this.objectMapper = objectMapper;
        this.schemaHashCalculator = schemaHashCalculator;
        this.argumentSchemaValidator = argumentSchemaValidator;
        this.discoveryScheduler = discoveryScheduler;
        this.registryProperties = registryProperties;
        this.clock = clock;
        this.cacheHitCounter = Counter.builder("app.mcp.tool.registry.cache.hit")
            .description("MCP 工具注册表本地快照命中次数").register(meterRegistry);
        this.cacheMissCounter = Counter.builder("app.mcp.tool.registry.cache.miss")
            .description("MCP 工具注册表本地快照未命中次数").register(meterRegistry);
        this.refreshSuccessCounter = Counter.builder("app.mcp.tool.registry.refresh.success")
            .description("MCP 工具注册表刷新成功次数").register(meterRegistry);
        this.refreshFailureCounter = Counter.builder("app.mcp.tool.registry.refresh.failure")
            .description("MCP 工具注册表刷新失败次数").register(meterRegistry);
        this.staleSnapshotCounter = Counter.builder("app.mcp.tool.registry.snapshot.stale")
            .description("MCP 工具注册表超过最大陈旧时间的次数").register(meterRegistry);
    }

    /** 兼容现有单元测试构造方式，并固定使用 UTC 系统时钟。 */
    public McpToolService(ObjectProvider<List<McpSyncClient>> mcpClientsProvider,
        ToolCallProperties toolCallProperties, ToolExecutionErrorAnalyzer toolExecutionErrorAnalyzer,
        ObjectMapper objectMapper, McpToolSchemaHashCalculator schemaHashCalculator,
        ToolArgumentSchemaValidator argumentSchemaValidator, McpToolDiscoveryScheduler discoveryScheduler,
        McpToolRegistryProperties registryProperties, MeterRegistry meterRegistry) {
        this(mcpClientsProvider, toolCallProperties, toolExecutionErrorAnalyzer, objectMapper,
            schemaHashCalculator, argumentSchemaValidator, discoveryScheduler, registryProperties,
            meterRegistry, Clock.systemUTC());
    }

    /** 获取步骤：1、优先读取本地快照；2、缺失或过期时合并并发刷新；
     * 3、将 MCP 故障转换为依赖失败。 */
    public Mono<List<ToolDefinition>> getAvailableToolsReactive() {
        return Mono.defer(() -> {
            McpToolRegistrySnapshot snapshot = toolRegistryCache.getIfPresent(TOOL_REGISTRY_CACHE_KEY);
            if (snapshot != null && !snapshot.isOlderThan(clock.instant(), registryProperties.getMaxStaleTime())) {
                cacheHitCounter.increment();
                return Mono.just(snapshot.getTools());
            }
            if (snapshot == null) {
                cacheMissCounter.increment();
            } else {
                staleSnapshotCounter.increment();
            }
            Duration timeout = snapshot == null
                ? registryProperties.getInitialLoadTimeout() : registryProperties.getRefreshTimeout();
            return refreshToolSnapshotReactive().timeout(timeout)
                .map(McpToolRegistrySnapshot::getTools)
                .onErrorMap(discoveryScheduler::isCapacityUnavailable,
                    exception -> AgentException.dependencyUnavailable("MCP 工具发现资源暂时繁忙", exception))
                .onErrorMap(TimeoutException.class,
                    exception -> AgentException.dependencyUnavailable("MCP 工具列表加载超时", exception));
        });
    }

    /** 刷新步骤：1、合并并发的 MCP 工具列表请求；2、校验后原子替换快照；
     * 3、失败时保留旧快照。 */
    public Mono<McpToolRegistrySnapshot> refreshToolSnapshotReactive() {
        return Mono.defer(() -> {
            Mono<McpToolRegistrySnapshot> current = refreshingToolList.get();
            if (current != null) {
                return current;
            }
            AtomicReference<Mono<McpToolRegistrySnapshot>> createdReference = new AtomicReference<>();
            Mono<McpToolRegistrySnapshot> created = discoveryScheduler.submitReactive(this::discoverAvailableTools)
                .map(tools -> new McpToolRegistrySnapshot(tools, clock.instant()))
                .doOnNext(snapshot -> {
                    toolRegistryCache.put(TOOL_REGISTRY_CACHE_KEY, snapshot);
                    refreshSuccessCounter.increment();
                })
                .doOnError(exception -> refreshFailureCounter.increment())
                .doFinally(signal -> refreshingToolList.compareAndSet(createdReference.get(), null))
                .cache();
            createdReference.set(created);
            if (refreshingToolList.compareAndSet(null, created)) {
                return created;
            }
            return refreshToolSnapshotReactive();
        });
    }

    /** 使当前快照失效，供远端返回工具契约变化或工具下线时触发下一次重新发现。 */
    public void invalidateToolSnapshot() {
        toolRegistryCache.invalidate(TOOL_REGISTRY_CACHE_KEY);
    }

    /** 直接发现 MCP 工具，业务任务应使用带缓存和刷新保护的工具列表入口。 */
    public List<ToolDefinition> discoverTools() {
        return discoverAvailableTools().stream().map(McpToolEntry::definition).toList();
    }

    /**
     * 读取当前可用 MCP 工具，供 Agent 主循环使用。
     *
     * <p>读取和刷新仍使用 MCP 工具发现专用线程池；主循环只看到普通的工具列表。</p>
     */
    public synchronized List<ToolDefinition> listAvailableTools() {
        McpToolRegistrySnapshot snapshot = toolRegistryCache.getIfPresent(TOOL_REGISTRY_CACHE_KEY);
        if (snapshot != null && !snapshot.isOlderThan(clock.instant(), registryProperties.getMaxStaleTime())) {
            cacheHitCounter.increment();
            return snapshot.getTools();
        }
        if (snapshot == null) {
            cacheMissCounter.increment();
        } else {
            staleSnapshotCounter.increment();
        }
        long startedNanos = System.nanoTime();
        HarnessLog.event("MCP_TOOL_DISCOVERY_STARTED", null)
            .field("source", "SYNC_MAIN_LOOP").field("snapshotStatus", snapshot == null ? "MISS" : "STALE").info();
        try {
            List<McpToolEntry> tools = discoveryScheduler.submitAndWait(this::discoverAvailableTools);
            McpToolRegistrySnapshot refreshed = new McpToolRegistrySnapshot(tools, clock.instant());
            toolRegistryCache.put(TOOL_REGISTRY_CACHE_KEY, refreshed);
            refreshSuccessCounter.increment();
            HarnessLog.event("MCP_TOOL_DISCOVERY_FINISHED", null).field("source", "SYNC_MAIN_LOOP")
                .field("toolCount", tools.size()).field("durationMs", elapsedMillis(startedNanos)).info();
            return refreshed.getTools();
        } catch (RuntimeException exception) {
            refreshFailureCounter.increment();
            HarnessLog.event("MCP_TOOL_DISCOVERY_FAILED", null).field("source", "SYNC_MAIN_LOOP")
                .field("durationMs", elapsedMillis(startedNanos))
                .field("exceptionType", exception.getClass().getSimpleName()).error();
            throw exception;
        }
    }

    /** 刷新 MCP 工具快照，供定时刷新器使用；失败时保留上一次成功快照。 */
    public synchronized McpToolRegistrySnapshot refreshToolSnapshot() {
        try {
            List<McpToolEntry> tools = discoveryScheduler.submitAndWait(this::discoverAvailableTools);
        McpToolRegistrySnapshot snapshot = new McpToolRegistrySnapshot(tools, clock.instant());
            toolRegistryCache.put(TOOL_REGISTRY_CACHE_KEY, snapshot);
            refreshSuccessCounter.increment();
            return snapshot;
        } catch (RuntimeException exception) {
            refreshFailureCounter.increment();
            throw exception;
        }
    }

    /** 发现步骤：1. 获取已配置的 MCP 客户端；2. 完成协议初始化；
     * 3. 读取并校验完整工具列表。 */
    private List<McpToolEntry> discoverAvailableTools() {
        long startedNanos = System.nanoTime();
        List<McpSyncClient> mcpClients = mcpClientsProvider.getIfAvailable(List::of);
        if (mcpClients.isEmpty()) {
            throw AgentException.dependencyUnavailable("没有可用的 MCP 客户端配置");
        }
        try {
            mcpClients.forEach(this::initializeMcpClientOnce);
            List<McpToolEntry> mcpTools = getMcpToolEntries(mcpClients);
            // 工具重名属于工具列表级错误，必须在模型看到工具前拒绝，
            // 避免模型调用后无法回填对应结果。
            indexMcpToolsByName(mcpTools);
            HarnessLog.event("MCP_TOOL_LIST_READ", null).field("clientCount", mcpClients.size())
                .field("toolCount", mcpTools.size()).field("durationMs", elapsedMillis(startedNanos)).info();
            return List.copyOf(mcpTools);
        } catch (AgentException exception) {
            HarnessLog.event("MCP_TOOL_LIST_READ_REJECTED", null).field("clientCount", mcpClients.size())
                .field("durationMs", elapsedMillis(startedNanos))
                .field("exceptionType", exception.getClass().getSimpleName()).warn();
            throw exception;
        } catch (RuntimeException exception) {
            HarnessLog.event("MCP_TOOL_LIST_READ_FAILED", null).field("clientCount", mcpClients.size())
                .field("durationMs", elapsedMillis(startedNanos))
                .field("exceptionType", exception.getClass().getSimpleName()).error();
            throw AgentException.dependencyUnavailable("连接 MCP 服务或读取工具列表失败", exception);
        }
    }

    /** 计算工具发现耗时，避免系统时间调整影响首请求慢问题的判断。 */
    private long elapsedMillis(long startedNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
    }

    /** 将模型调用转换为不可变计划，冻结工具、参数和工具定义，
     * 避免执行期间语义变化。 */
    public List<PreparedToolExecution> prepareExecutions(List<ToolCallValidationResult> decisions) {
        McpToolRegistrySnapshot snapshot = toolRegistryCache.getIfPresent(TOOL_REGISTRY_CACHE_KEY);
        if (snapshot == null) {
            throw AgentException.dependencyUnavailable("MCP 工具快照不可用");
        }
        Map<String, McpToolEntry> mcpToolsByName = snapshot.getToolsByName();
        return decisions.stream().map(decision -> prepareExecution(decision, mcpToolsByName)).toList();
    }

    /**
     * 保留 MCP 服务单元测试和迁移期调用的框架回调入口，转换后仍沿用统一领域
     * 执行计划。
     * 新业务代码应使用不携带 Spring AI 类型的 {@link #prepareExecutions(List)}。
     */
    public List<PreparedToolExecution> prepareExecutions(List<ToolCallValidationResult> decisions,
        List<ToolCallback> callbacks) {
        Map<String, McpToolEntry> toolsByName = new LinkedHashMap<>();
        for (ToolCallback callback : callbacks) {
            org.springframework.ai.tool.definition.ToolDefinition definition = callback.getToolDefinition();
            ToolDefinition domainDefinition = new ToolDefinition(definition.name(), definition.description(),
                definition.inputSchema());
            ToolInvocationTarget target = (arguments, context) -> callback.call(arguments,
                new ToolContext(context == null ? Map.of() : context));
            McpToolEntry entry = new McpToolEntry(domainDefinition, target);
            if (toolsByName.putIfAbsent(domainDefinition.name(), entry) != null) {
                throw AgentException.dependencyUnavailable(
                    "MCP 返回了重复的工具名称: " + domainDefinition.name());
            }
        }
        return decisions.stream().map(decision -> prepareExecution(decision, toolsByName)).toList();
    }

    /** 执行已完成前置校验的 MCP 计划，并把成功、失败和未知结果统一返回给 Harness。 */
    @HarnessObserved(event = "MCP_TOOL")
    public ToolExecutionResult executeTool(String taskId, PreparedToolExecution execution) {
        ToolCall toolCall = execution.toolCall();
        if (!execution.isExecutable()) {
            ToolErrorType rejectionType = execution.rejectionType();
            return buildErrorResult(toolCall, rejectionType, false, 0);
        }
        return executeWithRetry(taskId, toolCall, execution.invocationTarget(),
            execution.argumentsJson(), execution.schemaHash());
    }

    /** 完成工具存在性、参数和工具定义校验，决定调用是否可以进入远程执行阶段。 */
    private PreparedToolExecution prepareExecution(ToolCallValidationResult decision,
        Map<String, McpToolEntry> mcpToolsByName) {
        ToolCall toolCall = decision.toolCall();
        if (!decision.isAllowed()) {
            return PreparedToolExecution.rejected(toolCall, decision.rejectionType());
        }
        McpToolEntry mcpTool = mcpToolsByName.get(toolCall.name());
        if (mcpTool == null) {
            return PreparedToolExecution.rejected(toolCall, ToolErrorType.TOOL_NOT_FOUND);
        }
        String toolArguments = toolCall.arguments() == null ? "{}" : toolCall.arguments();
        JsonNode argumentsNode = parseArgumentObject(toolArguments);
        if (argumentsNode == null) {
            return PreparedToolExecution.rejected(toolCall, ToolErrorType.INVALID_ARGUMENTS);
        }
        String schemaHash = schemaHashCalculator.calculate(mcpTool.definition());
        if (!argumentSchemaValidator.isValid(mcpTool.definition(), schemaHash, argumentsNode)) {
            return PreparedToolExecution.rejected(toolCall, ToolErrorType.INVALID_ARGUMENTS);
        }
        return PreparedToolExecution.executable(toolCall, mcpTool.target(), toolArguments, schemaHash);
    }

    /** 从所有已初始化客户端读取完整工具列表，并保留结构化结果和原始工具名。 */
    private List<McpToolEntry> getMcpToolEntries(List<McpSyncClient> mcpClients) {
        List<McpToolEntry> entries = new ArrayList<>();
        for (McpSyncClient client : mcpClients) {
            String cursor = null;
            do {
                var result = cursor == null ? client.listTools() : client.listTools(cursor);
                result.tools().forEach(tool -> {
                    McpToolExecutor target = new McpToolExecutor(client, tool, objectMapper);
                    entries.add(new McpToolEntry(target.getDefinition(), target));
                });
                cursor = result.nextCursor();
            } while (cursor != null && !cursor.isBlank());
        }
        return List.copyOf(entries);
    }

    /** 对单个 MCP 客户端做并发安全的惰性初始化，避免多个任务重复执行协议握手。 */
    private void initializeMcpClientOnce(McpSyncClient mcpClient) {
        // 延迟初始化让进程启动不依赖 MCP，并避免并发请求重复初始化同一个客户端。
        synchronized (mcpClient) {
            if (!mcpClient.isInitialized()) {
                mcpClient.initialize();
            }
        }
    }

    /** 建立本轮工具名称索引，并在名称冲突时阻止模型拿到无法唯一定位的工具列表。 */
    private Map<String, McpToolEntry> indexMcpToolsByName(List<McpToolEntry> mcpTools) {
        Map<String, McpToolEntry> mcpToolsByName = new LinkedHashMap<>();
        for (McpToolEntry mcpTool : mcpTools) {
            String mcpToolName = mcpTool.definition().name();
            if (mcpToolsByName.putIfAbsent(mcpToolName, mcpTool) != null) {
                throw AgentException.dependencyUnavailable("MCP 返回了重复的工具名称: " + mcpToolName);
            }
        }
        return Map.copyOf(mcpToolsByName);
    }

    /** 调用 MCP 工具并只对明确的瞬时故障重试，避免不确定的副作用被重复触发。 */
    private ToolExecutionResult executeWithRetry(String taskId, ToolCall toolCall,
        ToolInvocationTarget mcpTool, String toolArguments, String schemaHash) {
        ToolExecutionResult lastResult = null;
        for (int attempt = 1; attempt <= toolCallProperties.getMaxAttemptsPerCall(); attempt++) {
            long attemptStartNanos = System.nanoTime();
            try {
                Map<String, Object> invocationContext = Map.of(
                    "expectedSchemaHash", schemaHash,
                    "taskId", taskId,
                    "toolCallId", toolCall.id(),
                    "idempotencyKey", ToolIdempotencyKeyGenerator.generate(taskId, toolCall.id()));
                String toolOutput = mcpTool.invoke(toolArguments, invocationContext);
                ToolExecutionResult result = validateToolOutput(toolCall, attempt, toolOutput)
                    .withSchemaHash(schemaHash);
                if (result.getStatus() == ToolResultStatus.REJECTED) {
                    invalidateToolSnapshot();
                    HarnessLog.event("MCP_TOOL_REMOTE_REJECTED", taskId)
                        .field("toolCallId", toolCall.id()).field("toolName", toolCall.name())
                        .field("snapshotInvalidated", true).warn();
                }
                logAttempt(taskId, result, attemptStartNanos);
                // MCP 已记录不确定结果时仍使用原幂等键重试，由执行记录和下游共同去重。
                if (result.getStatus() == ToolResultStatus.UNKNOWN
                    && attempt < toolCallProperties.getMaxAttemptsPerCall()) {
                    if (!waitBeforeRetry()) {
                        return buildInterruptedResult(toolCall, attempt);
                    }
                    continue;
                }
                return result;
            } catch (RuntimeException exception) {
                ToolExecutionFailure failure = toolExecutionErrorAnalyzer.analyze(exception);
                boolean shouldRetry = failure.retryable()
                    && attempt < toolCallProperties.getMaxAttemptsPerCall();
                lastResult = buildErrorResult(toolCall, failure.errorType(), shouldRetry,
                    attempt).withSchemaHash(schemaHash);
                logAttempt(taskId, lastResult, attemptStartNanos);
                if (!shouldRetry) {
                    return lastResult;
                }
                if (!waitBeforeRetry()) {
                    return buildInterruptedResult(toolCall, attempt);
                }
            }
        }
        return lastResult;
    }

    /** 校验 MCP 结果协议和原始响应安全上限，模型展示大小由后续格式化阶段控制。 */
    private ToolExecutionResult validateToolOutput(ToolCall toolCall, int attempt,
        String toolOutput) {
        if (toolOutput == null || toolOutput.isBlank()) {
            return buildErrorResult(toolCall, ToolErrorType.EMPTY_RESULT, false, attempt);
        }
        if (exceedsUtf8ByteLimit(toolOutput, toolCallProperties.getMaxRawResultBytes())) {
            return buildErrorResult(toolCall, ToolErrorType.RESULT_TOO_LARGE, false, attempt);
        }
        try {
            JsonNode envelope = objectMapper.readTree(toolOutput);
            return parseStructuredResult(toolCall, attempt, envelope);
        } catch (JacksonException exception) {
            return buildErrorResult(toolCall, ToolErrorType.INVALID_RESULT, false, attempt);
        }
    }

    /**
     * 按 UTF-8 字节数提前终止计算，避免为异常大结果再创建一份字节数组。
     */
    private boolean exceedsUtf8ByteLimit(String value, int maximumBytes) {
        long bytes = 0;
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            if (current <= 0x7F) {
                bytes++;
            } else if (current <= 0x7FF) {
                bytes += 2;
            } else if (Character.isHighSurrogate(current) && index + 1 < value.length()
                && Character.isLowSurrogate(value.charAt(index + 1))) {
                bytes += 4;
                index++;
            } else {
                bytes += 3;
            }
            if (bytes > maximumBytes) {
                return true;
            }
        }
        return false;
    }

    /** 确认模型参数是合法 JSON 对象，避免非法输入进入远程 MCP 服务。 */
    private JsonNode parseArgumentObject(String toolArguments) {
        try {
            JsonNode argumentsNode = objectMapper.readTree(toolArguments);
            return argumentsNode != null && argumentsNode.isObject() ? argumentsNode : null;
        } catch (JacksonException exception) {
            return null;
        }
    }

    /** 解析 MCP 三字段结果信封，并区分成功、失败和无法确认的远程执行状态。 */
    private ToolExecutionResult parseStructuredResult(ToolCall toolCall, int attempt,
        JsonNode envelope) {
        if (!hasValidEnvelope(envelope)) {
            return buildErrorResult(toolCall, ToolErrorType.INVALID_RESULT, false, attempt);
        }
        ToolResultStatus status;
        try {
            status = ToolResultStatus.valueOf(envelope.get("status").asText());
        } catch (IllegalArgumentException exception) {
            return buildErrorResult(toolCall, ToolErrorType.INVALID_RESULT, false, attempt);
        }
        JsonNode result = envelope.get("result");
        if (!isValidResultForStatus(status, result)) {
            return buildErrorResult(toolCall, ToolErrorType.INVALID_RESULT, false, attempt);
        }
        if (status != ToolResultStatus.SUCCESS && status != ToolResultStatus.SUCCESS_NO_DATA) {
            ToolErrorType errorType = status == ToolResultStatus.UNKNOWN
                ? ToolErrorType.UNKNOWN : ToolErrorType.TOOL_EXECUTION_ERROR;
            return ToolExecutionResult.remoteFailure(toolCall.id(), toolCall.name(), status,
                envelope.get("description").asText(), errorType, attempt);
        }
        return ToolExecutionResult.success(toolCall.id(), toolCall.name(), status,
            envelope.get("description").asText(), result, attempt);
    }

    private boolean hasValidEnvelope(JsonNode envelope) {
        return envelope != null && envelope.isObject() && envelope.size() == 3
            && envelope.hasNonNull("status") && envelope.get("status").isTextual()
            && envelope.hasNonNull("description") && envelope.get("description").isTextual()
            && !envelope.get("description").asText().isBlank()
            && envelope.get("description").asText().length() <= toolCallProperties.getMaxErrorMessageCharacters()
            && envelope.has("result");
    }

    private boolean isValidResultForStatus(ToolResultStatus status, JsonNode result) {
        if (status == ToolResultStatus.SUCCESS) {
            return result != null && !result.isNull() && !result.isMissingNode()
                && (!result.isTextual() || !result.asText().isBlank())
                && (!(result.isArray() || result.isObject()) || !result.isEmpty());
        }
        if (status == ToolResultStatus.SUCCESS_NO_DATA) {
            // 无数据结果允许携带查询条件、提交版本等元数据，帮助模型调整下一次检索，
            // 但仍禁止用普通文本伪装结构化无数据响应。
            return result != null && !result.isNull() && (result.isArray() || result.isObject());
        }
        return result == null || result.isNull();
    }

    /** 在瞬时故障重试前执行退避等待，并在任务取消或线程中断时停止继续重试。 */
    private boolean waitBeforeRetry() {
        try {
            TimeUnit.MILLISECONDS.sleep(toolCallProperties.getRetryInterval().toMillis());
            return true;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** 重试等待中断时保留远端结果未知语义，避免把已执行操作误记为确定失败。 */
    private ToolExecutionResult buildInterruptedResult(ToolCall toolCall, int attempt) {
        return buildErrorResult(toolCall, ToolErrorType.UNKNOWN, false, attempt);
    }

    /** 创建带调用标识、工具名和重试属性的标准错误结果，供落库和模型回填使用。 */
    private ToolExecutionResult buildErrorResult(ToolCall toolCall, ToolErrorType errorType,
        boolean retryable, int attempts) {
        return ToolExecutionResult.error(toolCall.id(), toolCall.name(), errorType, retryable, attempts);
    }

    /** 记录工具调用性能和状态，但不写入参数或远程结果，避免敏感信息泄露。 */
    private void logAttempt(String taskId, ToolExecutionResult result, long attemptStartNanos) {
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - attemptStartNanos);
        String errorType = result.getErrorType() == null ? null : result.getErrorType().name();
        HarnessLog.event("MCP_TOOL_ATTEMPT", taskId).field("toolCallId", result.getToolCallId())
            .field("toolName", result.getToolName()).field("attempt", result.getAttempts())
            .field("status", result.getStatus()).field("errorType", errorType)
            .field("retryable", result.isRetryable()).field("durationMs", elapsedMillis).info();
    }
}
