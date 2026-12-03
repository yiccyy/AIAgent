package com.aiagent.mcp.tool.service;

import com.aiagent.mcp.config.properties.ToolExecutionProperties;
import com.aiagent.mcp.config.tool.McpDatabaseExecutor;
import com.aiagent.mcp.tool.repository.McpToolExecutionEntity;
import com.aiagent.mcp.tool.repository.McpToolExecutionRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** 统一管理 MCP 工具调用的持久化幂等执行，不依赖单实例内存锁。 */
@Service
public class McpToolExecutionService {

    private final McpToolExecutionRepository repository;
    private final ToolExecutionProperties properties;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final McpDatabaseExecutor databaseExecutor;

    /** 注入执行记录、配置和数据库专用线程池。 */
    public McpToolExecutionService(McpToolExecutionRepository repository, ToolExecutionProperties properties,
        ObjectMapper objectMapper, Clock clock, McpDatabaseExecutor databaseExecutor) {
        this.repository = repository;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.databaseExecutor = databaseExecutor;
    }

    /**
     * 执行步骤：1、校验幂等键并计算稳定参数摘要；2、用唯一键争取首次执行权；
     * 3、冲突时等待原结果或条件接管失联执行者；4、仅当前执行者写入终态。
     */
    public McpToolExecutionResult execute(String key, String toolName, Map<String, Object> arguments,
        Supplier<McpToolExecutionResult> action) {
        validateKey(key);
        String requestHash = hashRequest(toolName, arguments);
        String ownerId = UUID.randomUUID().toString();
        Instant now = clock.instant();
        if (databaseExecutor.executeAndWait(() -> repository.create(key, toolName, requestHash, ownerId,
            now, now.plus(properties.getLeaseDuration())))) {
            if (databaseExecutor.executeAndWait(() -> repository.claim(key, ownerId, ownerId,
                now, now.plus(properties.getLeaseDuration())))) {
                return runAndSave(key, ownerId, action, false);
            }
        }
        return recoverExisting(key, toolName, requestHash, ownerId, action);
    }

    /** 重复请求只能复用同一工具和参数；超期租约使用条件更新争取接管权。 */
    private McpToolExecutionResult recoverExisting(String key, String toolName, String requestHash,
        String ownerId, Supplier<McpToolExecutionResult> action) {
        long deadline = System.nanoTime() + properties.getWaitTimeout().toNanos();
        while (true) {
            McpToolExecutionEntity current = required(key);
            if (!toolName.equals(current.getToolName()) || !requestHash.equals(current.getRequestHash())) {
                return rejected("同一幂等键对应的工具或参数不一致");
            }
            if (isCompleted(current)) {
                return readResult(current);
            }
            Instant now = clock.instant();
            if (canClaim(current, now) && databaseExecutor.executeAndWait(() -> repository.claim(key,
                current.getOwnerId(), ownerId, now, now.plus(properties.getLeaseDuration())))) {
                return runAndSave(key, ownerId, action, true);
            }
            if (System.nanoTime() >= deadline || !waitForNextPoll()) {
                return unknown("工具仍在执行，请使用原幂等键查询结果");
            }
        }
    }

    /** 先保存原始信封再返回；写入失败时由相同幂等键的后续请求继续核对。 */
    private McpToolExecutionResult runAndSave(String key, String ownerId,
        Supplier<McpToolExecutionResult> action, boolean recovered) {
        McpToolExecutionResult result;
        try {
            result = action.get();
        } catch (RuntimeException exception) {
            // 工具可能已触达下游，未知异常只能在同键重试时由下游去重并核对。
            result = unknown("工具执行结果暂时无法确认");
        }
        if (!isValidEnvelope(result.getEnvelope())) {
            result = unknown("工具未返回有效的结果协议");
        }
        if (recovered && "REJECTED".equals(result.getEnvelope().get("status"))) {
            // 旧操作可能已生效；新版本拒绝重放不能推翻原操作尚未确认的事实。
            result = unknown("原操作结果未确认，当前工具版本无法安全核对");
        }
        String status = String.valueOf(result.getEnvelope().get("status"));
        String state = "UNKNOWN".equals(status) ? "UNKNOWN"
            : result.isError() || "FAILED".equals(status) || "REJECTED".equals(status)
                ? "FAILED" : "SUCCEEDED";
        try {
            String resultJson = serialize(result.getEnvelope());
            McpToolExecutionResult completedResult = result;
            if (databaseExecutor.executeAndWait(() -> repository.complete(key, ownerId, state, resultJson,
                completedResult.isError(), clock.instant()))) {
                return result;
            }
        } catch (RuntimeException exception) {
            // 下游已可能完成，禁止把本地结果落库故障报告成确定失败。
            return unknown("工具结果保存失败，请使用原幂等键重试");
        }
        McpToolExecutionEntity current = required(key);
        return isCompleted(current) ? readResult(current)
            : unknown("执行权已转移，等待当前执行者确认结果");
    }

    /** 只有已经持久化结果的状态可以直接返回给重复请求。 */
    private boolean isCompleted(McpToolExecutionEntity current) {
        return "SUCCEEDED".equals(current.getStatus()) || "FAILED".equals(current.getStatus());
    }

    /** 无效信封不能写成成功终态，否则重复请求会永久得到不可用结果。 */
    private boolean isValidEnvelope(Map<String, Object> envelope) {
        if (envelope.size() != 3 || !(envelope.get("status") instanceof String status)
            || !(envelope.get("description") instanceof String description) || description.isBlank()
            || !envelope.containsKey("result")) {
            return false;
        }
        if ("SUCCESS".equals(status) || "SUCCESS_NO_DATA".equals(status)) {
            return envelope.get("result") != null;
        }
        return ("FAILED".equals(status) || "REJECTED".equals(status) || "UNKNOWN".equals(status))
            && envelope.get("result") == null;
    }

    /** 待执行、结果未知或租约过期时允许条件接管。 */
    private boolean canClaim(McpToolExecutionEntity current, Instant now) {
        return "UNKNOWN".equals(current.getStatus())
            || "PENDING".equals(current.getStatus())
            || "RUNNING".equals(current.getStatus()) && current.getLeaseUntil().isBefore(now);
    }

    /** 读取唯一执行记录；创建后不可见属于存储故障。 */
    private McpToolExecutionEntity required(String key) {
        McpToolExecutionEntity current = databaseExecutor.executeAndWait(() -> repository.find(key));
        if (current == null) {
            throw new IllegalStateException("幂等工具记录创建后无法读取");
        }
        return current;
    }

    /** 从持久化原始信封恢复与首次调用相同的结果。 */
    private McpToolExecutionResult readResult(McpToolExecutionEntity current) {
        try {
            Map<String, Object> envelope = objectMapper.readValue(current.getResultJson(), new TypeReference<>() {});
            return new McpToolExecutionResult(envelope, current.isResultError());
        } catch (JacksonException exception) {
            throw new IllegalStateException("已完成的工具结果无法读取", exception);
        }
    }

    /** 构造不允许再次执行的标准拒绝信封。 */
    private McpToolExecutionResult rejected(String description) {
        return new McpToolExecutionResult(envelope("REJECTED", description), true);
    }

    /** 构造尚不能确认下游最终结果的标准信封。 */
    private McpToolExecutionResult unknown(String description) {
        return new McpToolExecutionResult(envelope("UNKNOWN", description), false);
    }

    /** 统一创建带空业务结果的三字段信封。 */
    private Map<String, Object> envelope(String status, String description) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("status", status);
        envelope.put("description", description);
        envelope.put("result", null);
        return envelope;
    }

    /** 等待当前执行者完成；中断时保留线程中断标记。 */
    private boolean waitForNextPoll() {
        try {
            Thread.sleep(properties.getPollInterval().toMillis());
            return true;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** 校验 Agent 生成的固定长度哈希键，拒绝模型或外部请求自造格式。 */
    private void validateKey(String key) {
        if (key == null || !key.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("MCP 工具调用缺少有效的幂等键");
        }
    }

    /** 参数映射递归排序，避免同一 JSON 对象因字段顺序变化触发错误的幂等冲突。 */
    private String hashRequest(String toolName, Map<String, Object> arguments) {
        String source = toolName + "\0" + serialize(normalize(arguments));
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("运行环境不支持 SHA-256", exception);
        }
    }

    /** 递归排序对象字段，保留数组顺序。 */
    private Object normalize(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> sorted = new TreeMap<>();
            map.forEach((key, item) -> sorted.put(String.valueOf(key), normalize(item)));
            return sorted;
        }
        if (value instanceof List<?> list) {
            List<Object> normalized = new ArrayList<>(list.size());
            list.forEach(item -> normalized.add(normalize(item)));
            return normalized;
        }
        return value;
    }

    /** 序列化请求或结果，失败时不把无效内容写入终态。 */
    private String serialize(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("工具请求或结果无法序列化", exception);
        }
    }
}
