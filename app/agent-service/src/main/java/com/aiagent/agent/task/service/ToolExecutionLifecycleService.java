package com.aiagent.agent.task.service;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.observability.management.ToolObservationRecorder;
import com.aiagent.agent.task.entity.AgentEventEntity;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.entity.ToolExecutionEntity;
import com.aiagent.agent.task.enums.AgentEventSource;
import com.aiagent.agent.task.enums.AgentEventTargetType;
import com.aiagent.agent.task.enums.AgentEventType;
import com.aiagent.agent.task.enums.ToolExecutionLifecycleStatus;
import com.aiagent.agent.tool.model.PreparedToolExecution;
import com.aiagent.agent.tool.model.ToolErrorType;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.model.ToolResultStatus;
import com.aiagent.agent.tool.service.ToolResultFormatter;
import com.aiagent.agent.tool.service.ToolIdempotencyKeyGenerator;
import com.aiagent.agent.tool.service.ToolResultSnapshot;
import com.aiagent.agent.tool.service.ToolResultSnapshotReference;
import com.aiagent.agent.tool.service.ToolResultSnapshotStore;
import com.aiagent.agent.tool.service.DefaultToolResultSnapshotStore;

import java.time.Clock;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Objects;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import reactor.core.publisher.Mono;

/**
 * 统一管理工具执行记录的状态流转和生命周期持久化。
 *
 * <p>正常主线：PENDING -> RUNNING -> 成功、失败、超时或未知；</p>
 * <p>执行前拒绝：PENDING -> REJECTED；任务结束收尾：PENDING -> CANCELLED，RUNNING -> UNKNOWN。</p>
 *
 * <p>本类的“当前事务”方法只执行数据库写入和状态判断，</p>
 * <p>不创建新事务、不调用外部工具，供任务最终收尾事务复用。</p>
 */
@Slf4j
@Service
public class ToolExecutionLifecycleService {

    private final ConversationMapper conversationMapper;
    private final DatabaseOperationExecutor databaseOperationExecutor;
    private final TransactionTemplate transactionTemplate;
    private final ToolResultFormatter toolResultFormatter;
    private final Clock clock;
    private final ToolResultSnapshotStore snapshotStore;
    private ToolObservationRecorder toolObservationRecorder;

    /** 可选采集器不改变旧入口构造，生产工具计划与 PENDING 共用事务。 */
    @Autowired(required = false)
    public void setToolObservationRecorder(ToolObservationRecorder recorder) {
        this.toolObservationRecorder = recorder;
    }

    /** 使用生产快照实现创建工具生命周期服务。 */
    @Autowired
    public ToolExecutionLifecycleService(ConversationMapper conversationMapper,
        DatabaseOperationExecutor databaseOperationExecutor, TransactionTemplate transactionTemplate,
        ToolResultFormatter toolResultFormatter, ToolResultSnapshotStore snapshotStore, Clock clock) {
        this.conversationMapper = conversationMapper;
        this.databaseOperationExecutor = databaseOperationExecutor;
        this.transactionTemplate = transactionTemplate;
        this.toolResultFormatter = toolResultFormatter;
        this.snapshotStore = snapshotStore;
        this.clock = clock;
    }

    /** 兼容自定义快照存储的测试构造方式，并统一使用 UTC 系统时钟。 */
    public ToolExecutionLifecycleService(ConversationMapper conversationMapper,
        DatabaseOperationExecutor databaseOperationExecutor, TransactionTemplate transactionTemplate,
        ToolResultFormatter toolResultFormatter, ToolResultSnapshotStore snapshotStore) {
        this(conversationMapper, databaseOperationExecutor, transactionTemplate, toolResultFormatter,
            snapshotStore, Clock.systemUTC());
    }

    /** 使用默认快照存储实现创建测试服务，保持现有单元测试构造方式。 */
    public ToolExecutionLifecycleService(ConversationMapper conversationMapper,
        DatabaseOperationExecutor databaseOperationExecutor, TransactionTemplate transactionTemplate,
        ToolResultFormatter toolResultFormatter) {
        this(conversationMapper, databaseOperationExecutor, transactionTemplate, toolResultFormatter,
            new DefaultToolResultSnapshotStore(), Clock.systemUTC());
    }

    /** 在工具执行前记录完整批次，保证每个模型调用都有可追踪的生命周期起点。 */
    public Mono<Void> createPendingExecutionsReactive(String taskId, List<PreparedToolExecution> executions) {
        return createPendingExecutionsReactive(taskId, null, 0, executions);
    }

    /** 在校验当前实例执行权后，原子创建本轮全部 PENDING 工具记录和审计事件。 */
    public Mono<Void> createPendingExecutionsReactive(String taskId, String executorId, long executionVersion,
        List<PreparedToolExecution> executions) {
        return databaseOperationExecutor.executeReactive(() -> {
            transactionTemplate.executeWithoutResult(status ->
                createPendingExecutionsInTransaction(taskId, executorId, executionVersion, executions));
            return true;
        }).then();
    }

    /** 创建本轮全部 PENDING 工具记录，供 Agent 主循环调用。 */
    public void createPendingExecutions(String taskId, String executorId, long executionVersion,
        List<PreparedToolExecution> executions) {
        databaseOperationExecutor.execute(() -> {
            transactionTemplate.executeWithoutResult(status ->
                createPendingExecutionsInTransaction(taskId, executorId, executionVersion, executions));
            return true;
        });
    }

    /** 1、校验执行权并写 PENDING；2、同事务保存批次及成员；3、提交后才允许执行工具。 */
    public void createPendingExecutionsWithBatch(String taskId, String executorId, long executionVersion,
        int batchNo, Instant plannedAt, List<PreparedToolExecution> executions) {
        databaseOperationExecutor.execute(() -> {
            transactionTemplate.executeWithoutResult(status -> {
                createPendingExecutionsInTransaction(taskId, executorId, executionVersion, executions);
                if (toolObservationRecorder != null) {
                    toolObservationRecorder.planInTransaction(taskId, batchNo, plannedAt, executions);
                }
            });
            return true;
        });
    }

    /** 将工具从待执行推进到执行中，确保同一工具不会被多个实例或重复流程执行。 */
    public Mono<Void> markRunningReactive(String taskId, String toolCallId) {
        return markRunningReactive(taskId, null, 0, toolCallId);
    }

    /** 在事务内校验执行权，并只允许状态为 PENDING 的工具进入 RUNNING。 */
    public Mono<Void> markRunningReactive(String taskId, String executorId, long executionVersion,
        String toolCallId) {
        return databaseOperationExecutor.executeReactive(() -> {
            transactionTemplate.executeWithoutResult(status ->
                markRunningInTransaction(taskId, executorId, executionVersion, toolCallId));
            return true;
        }).then();
    }

    /** 推进工具状态到 RUNNING，供 Agent 主循环调用。 */
    public void markRunning(String taskId, String executorId, long executionVersion, String toolCallId) {
        databaseOperationExecutor.execute(() -> {
            transactionTemplate.executeWithoutResult(status ->
                markRunningInTransaction(taskId, executorId, executionVersion, toolCallId));
            return true;
        });
    }

    /** 保存工具最终结果和生命周期终态，避免迟到结果覆盖已经收敛的任务状态。 */
    public Mono<Void> completeExecutionReactive(String taskId, ToolExecutionResult result) {
        return completeExecutionReactive(taskId, null, 0, result);
    }

    /** 在事务内校验执行权，保存工具终态并追加可查询的工具完成事件。 */
    public Mono<Void> completeExecutionReactive(String taskId, String executorId, long executionVersion,
        ToolExecutionResult result) {
        return databaseOperationExecutor.executeReactive(() -> {
            transactionTemplate.executeWithoutResult(status ->
                completeExecutionInTransaction(taskId, executorId, executionVersion, result));
            return true;
        }).then();
    }

    /** 保存工具最终状态，供 Agent 主循环调用。 */
    public void completeExecution(String taskId, String executorId, long executionVersion,
        ToolExecutionResult result) {
        databaseOperationExecutor.execute(() -> {
            transactionTemplate.executeWithoutResult(status ->
                completeExecutionInTransaction(taskId, executorId, executionVersion, result));
            return true;
        });
    }

    /** 保存工具终态并返回结果快照 key，保证后续上下文压缩仍可回读原文。 */
    public String completeExecutionAndGetSnapshotKey(String taskId, String executorId, long executionVersion,
        ToolExecutionResult result) {
        AtomicReference<String> snapshotKey = new AtomicReference<>();
        databaseOperationExecutor.execute(() -> {
            transactionTemplate.executeWithoutResult(status -> snapshotKey.set(
                completeExecutionInTransaction(taskId, executorId, executionVersion, result)));
            return true;
        });
        return snapshotKey.get();
    }

    /** 在已有事务中创建本轮全部 PENDING 记录；这里只做数据库操作，不启动新事务。 */
    private void createPendingExecutionsInTransaction(String taskId, String executorId, long executionVersion,
        List<PreparedToolExecution> executions) {
        executions.forEach(execution -> {
            AgentTaskEntity task = executorId == null
                ? legacyTask(taskId) : lockAndValidateTask(taskId, executorId, executionVersion);
            ToolExecutionEntity entity = createPendingEntity(task, execution);
            conversationMapper.insertToolExecution(entity);
            persistEvent(task, event(taskId, task.getProblemId(), AgentEventType.TOOL_CREATED,
                entity.getId(), "{\"toolCallId\":\"" + execution.toolCall().id() + "\"}"),
                executorId, executionVersion);
        });
    }

    /** 在已有事务中把工具从 PENDING 推进到 RUNNING；不创建新事务。 */
    private void markRunningInTransaction(String taskId, String executorId, long executionVersion, String toolCallId) {
        AgentTaskEntity task = executorId == null ? legacyTask(taskId)
            : lockAndValidateTask(taskId, executorId, executionVersion);
        Instant startedAt = clock.instant();
        int changed = conversationMapper.markToolExecutionRunning(taskId, toolCallId, startedAt);
        if (changed != 1) {
            throw AgentException.conflict("工具执行状态已经变化，拒绝重复执行");
        }
        persistEvent(task, event(taskId, task.getProblemId(), AgentEventType.TOOL_STARTED,
            null, "{\"toolCallId\":\"" + toolCallId + "\"}"), executorId, executionVersion);
        if (toolObservationRecorder != null) {
            toolObservationRecorder.runningInTransaction(taskId, toolCallId, startedAt);
        }
    }

    /** 在已有事务中保存工具终态；迟到结果只记录日志，不覆盖已收敛状态。 */
    private String completeExecutionInTransaction(String taskId, String executorId, long executionVersion,
        ToolExecutionResult result) {
        AgentTaskEntity task = executorId == null ? legacyTask(taskId)
            : lockAndValidateTask(taskId, executorId, executionVersion);
        return completeExecutionInTransaction(task, executorId, executionVersion, result, clock.instant(), true);
    }

    /** 在指定事务中完成工具记录；只有正常执行路径才追加工具完成事件。 */
    private String completeExecutionInTransaction(AgentTaskEntity task, String executorId,
        long executionVersion, ToolExecutionResult result, Instant now, boolean publishEvent) {
        ToolExecutionCompletion completion = createCompletedEntity(task, result, now);
        ToolExecutionEntity entity = completion.entity();
        int changed = conversationMapper.completeToolExecution(entity);
        if (changed == 0) {
            if (!publishEvent) {
                boolean missingExecution = conversationMapper.findToolExecution(
                    task.getId(), result.getToolCallId()) == null;
                if (missingExecution) {
                    // 任务收尾可能遇到执行过程未成功写入 PENDING 的异常，
                    // 补写完整终态记录。
                    conversationMapper.insertToolExecution(entity);
                    observeTerminalInTransaction(task.getId());
                }
                return completion.snapshotKey();
            }
            log.warn("工具生命周期已由任务终态收敛，忽略迟到结果，taskId={}，toolCallId={}",
                task.getId(), result.getToolCallId());
            return completion.snapshotKey();
        }
        if (publishEvent) {
            persistEvent(task, event(task.getId(), task.getProblemId(), eventType(result), null,
                "{\"toolCallId\":\"" + result.getToolCallId() + "\"}"), executorId, executionVersion);
        }
        observeTerminalInTransaction(task.getId());
        return completion.snapshotKey();
    }

    /** 在任务最终收尾事务中补齐工具结果，不启动新事务，不调用外部工具。 */
    void saveCompletedExecutionInCurrentTransaction(AgentTaskEntity task, ToolExecutionResult result,
        Instant now) {
        completeExecutionInTransaction(task, null, 0, result, now, false);
    }

    /**
     * 在任务最终收尾事务中按执行阶段收敛遗留记录。
     *
     * <p>执行步骤：1、把尚未进入执行阶段的 PENDING 标记为 CANCELLED；
     * 2、把已经进入执行阶段的 RUNNING 标记为 UNKNOWN；
     * 3、两次更新复用任务收尾事务，避免收敛期间被旧实例继续推进。</p>
     */
    void completeUnfinishedExecutionsInCurrentTransaction(String taskId, Instant now) {
        conversationMapper.completePendingToolExecutions(taskId,
            ToolExecutionLifecycleStatus.CANCELLED.name(), null, "任务结束时工具尚未开始执行", now);
        conversationMapper.completeRunningToolExecutions(taskId,
            ToolExecutionLifecycleStatus.UNKNOWN.name(), ToolErrorType.UNKNOWN.name(),
            "工具已进入执行阶段，但任务结束时无法确认远端最终结果", now);
        observeTerminalInTransaction(taskId);
    }

    /** 生命周期提交后才更新观测，不允许事务回滚产生假的全部终态端点。 */
    private void observeTerminalInTransaction(String taskId) {
        if (toolObservationRecorder != null) {
            toolObservationRecorder.terminalInTransaction(taskId);
        }
    }

    /**
     * 根据不可变执行计划创建待执行审计记录，保留模型调用标识、参数和
     * 工具定义哈希。
     */
    private ToolExecutionEntity createPendingEntity(AgentTaskEntity task, PreparedToolExecution execution) {
        Instant now = clock.instant();
        ToolExecutionEntity entity = new ToolExecutionEntity();
        entity.setTaskId(task.getId());
        entity.setProblemId(task.getProblemId());
        entity.setToolCallId(execution.toolCall().id());
        entity.setIdempotencyKey(ToolIdempotencyKeyGenerator.generate(task.getId(), execution.toolCall().id()));
        entity.setToolName(execution.toolCall().name());
        entity.setArgumentsJson(normalizeArguments(execution.argumentsJson()));
        entity.setRequestedSchemaHash(execution.schemaHash());
        entity.setStatus(ToolExecutionLifecycleStatus.PENDING.name());
        entity.setAttempts(0);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        return entity;
    }

    /** 将统一工具结果转换为数据库审计记录，并保存模型可见结果和实际终态。 */
    private ToolExecutionCompletion createCompletedEntity(AgentTaskEntity task, ToolExecutionResult result,
        Instant now) {
        ToolExecutionEntity entity = new ToolExecutionEntity();
        entity.setTaskId(task.getId());
        entity.setProblemId(task.getProblemId());
        entity.setToolCallId(result.getToolCallId());
        entity.setIdempotencyKey(ToolIdempotencyKeyGenerator.generate(task.getId(), result.getToolCallId()));
        entity.setToolName(result.getToolName());
        entity.setArgumentsJson(result.getArgumentsJson());
        String rawResult = result.getResult() == null ? "null" : result.getResult().toString();
        entity.setResultHash(sha256(rawResult));
        entity.setResultSize((long) rawResult.getBytes(StandardCharsets.UTF_8).length);
        String snapshotKey = saveResultSnapshot(task.getId(), result, rawResult, entity.getResultHash());
        ToolExecutionResult modelResult = snapshotKey == null ? result : result.withSnapshotKey(snapshotKey);
        entity.setResultSentToModel(toolResultFormatter.formatForModel(modelResult));
        entity.setResultPath(snapshotKey);
        entity.setQueryTimezone(task.getQueryTimezone());
        entity.setQueryStartAt(task.getQueryStartAt());
        entity.setQueryEndAt(task.getQueryEndAt());
        entity.setStatus(toLifecycleStatus(result).name());
        entity.setErrorType(result.getErrorType() == null ? null : result.getErrorType().name());
        entity.setErrorMessage(result.isSuccess() ? null : result.getDescription());
        entity.setAttempts(result.getAttempts());
        entity.setDurationMs(result.getDurationMillis());
        entity.setRequestedSchemaHash(result.getSchemaHash());
        entity.setActualSchemaHash(result.getSchemaHash());
        entity.setCreatedAt(now);
        entity.setStartedAt(now.minusNanos(result.getDurationMillis() * 1_000_000L));
        entity.setCompletedAt(now);
        entity.setUpdatedAt(now);
        return new ToolExecutionCompletion(entity, snapshotKey);
    }

    /**
     * 保存每个工具调用终态的完整快照。结果大小只决定模型看到完整正文还是预览，
     * 不再决定是否外置；失败结果也保存终态元数据，保证每次调用都有统一快照引用。
     */
    private String saveResultSnapshot(String taskId, ToolExecutionResult result, String rawResult,
        String contentHash) {
        long sizeBytes = rawResult.getBytes(StandardCharsets.UTF_8).length;
        ToolResultSnapshot snapshot = new ToolResultSnapshot(taskId, result, rawResult, contentHash, sizeBytes);
        ToolResultSnapshotReference reference = snapshotStore.save(snapshot);
        return reference.available() ? reference.storageKey() : null;
    }

    /** 将工具生命周期实体和快照 key 作为同一事务结果返回，避免重复写入快照。 */
    private static final class ToolExecutionCompletion {

        private final ToolExecutionEntity entity;
        private final String snapshotKey;

        private ToolExecutionCompletion(ToolExecutionEntity entity, String snapshotKey) {
            this.entity = entity;
            this.snapshotKey = snapshotKey;
        }

        private ToolExecutionEntity entity() {
            return entity;
        }

        private String snapshotKey() {
            return snapshotKey;
        }
    }

    /** 1、使用工具原始结构化结果计算摘要；2、避免把模型解释当成事实哈希。 */
    private String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("运行环境缺少 SHA-256 算法", exception);
        }
    }

    /** 将模型可见结果状态映射为数据库生命周期状态，区分成功、拒绝、失败和未知。 */
    private ToolExecutionLifecycleStatus toLifecycleStatus(ToolExecutionResult result) {
        if (result.isSuccess()) {
            return ToolExecutionLifecycleStatus.SUCCEEDED;
        }
        if (result.getErrorType() == ToolErrorType.TIMEOUT) {
            return ToolExecutionLifecycleStatus.TIMEOUT;
        }
        if (result.getStatus() == ToolResultStatus.UNKNOWN) {
            return ToolExecutionLifecycleStatus.UNKNOWN;
        }
        if (result.getStatus() == ToolResultStatus.REJECTED) {
            return ToolExecutionLifecycleStatus.REJECTED;
        }
        return ToolExecutionLifecycleStatus.FAILED;
    }

    /** 将工具终态映射为可查询的运行事件。 */
    private AgentEventType eventType(ToolExecutionResult result) {
        return result.isSuccess() ? AgentEventType.TOOL_SUCCEEDED : AgentEventType.TOOL_FAILED;
    }

    /** 为工具生命周期事件分配严格递增序号，并与工具状态在同一事务中持久化。 */
    private void persistEvent(AgentTaskEntity task, AgentEventEntity event, String executorId,
        long executionVersion) {
        if (task.getConversationId() == null) {
            // 兼容旧入口：先尝试读取真实任务，避免新表唯一序号约束被默认值 0 触发。
            AgentTaskEntity persistedTask = conversationMapper.lockTask(task.getId());
            if (persistedTask == null || persistedTask.getConversationId() == null) {
                // 纯单元测试没有数据库任务，不写入依赖真实任务的事件表。
                return;
            }
            task = persistedTask;
            event.setProblemId(task.getProblemId());
        }
        int changed = conversationMapper.increaseTaskEventSequence(task.getId(), executorId, executionVersion);
        if (changed != 1) {
            throw AgentException.conflict("任务执行权已失效，拒绝写入工具事件");
        }
        event.setEventSequence(conversationMapper.findNextEventSequence(task.getId()) - 1);
        conversationMapper.insertAgentEvent(event);
    }

    /** 构造与任务和工具关联的追加式事件，供事件流和审计查询使用。 */
    private AgentEventEntity event(String taskId, String problemId, AgentEventType type, Long targetId,
        String data) {
        AgentEventEntity event = new AgentEventEntity();
        event.setTaskId(taskId);
        event.setProblemId(problemId);
        event.setEventType(type);
        event.setTargetType(AgentEventTargetType.TOOL);
        event.setTargetId(targetId);
        event.setEventSource(AgentEventSource.WORKER);
        event.setEventData(data);
        event.setCreatedAt(clock.instant());
        return event;
    }

    /** 锁定任务并校验运行状态和执行权，阻止旧实例继续写入工具状态和事件。 */
    private AgentTaskEntity lockAndValidateTask(String taskId, String executorId, long executionVersion) {
        AgentTaskEntity task = conversationMapper.lockTask(taskId);
        if (task == null || !"RUNNING".equals(task.getStatus())) {
            throw AgentException.conflict("任务不存在或已经结束");
        }
        if (executorId != null && (!executorId.equals(task.getCurrentExecutorId())
            || executionVersion != task.getExecutionVersion())) {
            throw AgentException.conflict("当前实例已经失去任务执行权");
        }
        return task;
    }

    /** 兼容已有单元测试和历史调用方，生产执行链路必须传入执行实例标识。 */
    private AgentTaskEntity legacyTask(String taskId) {
        AgentTaskEntity task = new AgentTaskEntity();
        task.setId(taskId);
        return task;
    }

    /** 将缺失参数统一为 JSON 对象，保证待执行审计记录始终具备可解析的参数形态。 */
    private String normalizeArguments(String arguments) {
        return Objects.requireNonNullElse(arguments, "{}");
    }
}
