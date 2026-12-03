package com.aiagent.agent.observability.management;

import com.aiagent.agent.config.properties.AppProperties.LlmProperties;
import com.aiagent.agent.llm.model.ModelCallScope;
import com.aiagent.agent.task.entity.ModelCallUsageEntity;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 运行期采集只提交脱敏快照，持久化故障计数并隔离，绝不重放模型或工具。 */
@Component
@ConditionalOnProperty(name = "app.observability.enabled", havingValue = "true")
public class RuntimeObservationRecorder {
    private final JdbcTemplate jdbc;
    private final ObservationQueryExecutor executor;
    private final LlmProperties modelProperties;
    private final MeterRegistry registry;
    private com.aiagent.agent.config.properties.AppProperties.ModelExecutionProperties executionProperties;
    private ObservationPriceService prices;

    /** 首次采用的价格包含缺失状态，后续新增价格不能静默改写历史费用。 */
    @org.springframework.beans.factory.annotation.Autowired
    public void setPrices(ObservationPriceService prices) {
        this.prices = prices;
    }

    /** 恢复阈值使用真正的调用超时配置，不能把正常长调用当成失联。 */
    @org.springframework.beans.factory.annotation.Autowired
    public void setExecutionProperties(
        com.aiagent.agent.config.properties.AppProperties.ModelExecutionProperties properties) {
        this.executionProperties = properties;
    }

    /** 装配本组件需要的可信配置与数据访问依赖。 */
    public RuntimeObservationRecorder(JdbcTemplate jdbc, ObservationQueryExecutor executor,
        LlmProperties modelProperties, MeterRegistry registry) {
        this.jdbc = jdbc;
        this.executor = executor;
        this.modelProperties = modelProperties;
        this.registry = registry;
    }

    /** 任务创建事务提交后记录模式快照，不能用之后更改的会话模式回填历史。 */
    public void taskStarted(String taskId) {
        // 模式在创建事务保存，开始事件不再用可变化的会话值回填。
    }

    /** 同一任务只记录首次成功写出的可见回答，模型生成文本不能代替 SSE 写出。 */
    public void firstAnswer(String taskId, long durationMs) {
        executor.observe(() -> jdbc.update("INSERT INTO task_observation"
            + "(task_id,tenant_id,first_answer_ms,first_answer_at,updated_at) "
            + "SELECT id,tenant_id,?,?,? FROM agent_task WHERE id=? ON DUPLICATE KEY UPDATE task_id=task_id",
            durationMs, Timestamp.from(Instant.now()), Timestamp.from(Instant.now()), taskId));
    }

    /** 主循环在实际订阅供应商流时创建调用事实，不将排队时间当作模型执行。 */
    public void startMain(String taskId, int round) {
        ObservedModelCall call = new ObservedModelCall(ModelCallScope.task(taskId),
            modelProperties.getModel(), null, round);
        startMain(call);
    }

    /** 供应商流实际订阅时记录携带完整请求摘要的主调用。 */
    public void startMain(ObservedModelCall call) {
        call.start();
        enqueue(call, "RUNNING", null, null, null, null, null, null);
    }

    /** 旧表完整用量仍保留，新表按任务与轮次去重，统一查询视图排除旧表同轮。 */
    public void finishMain(ModelCallUsageEntity usage) {
        ObservedModelCall call = new ObservedModelCall(ModelCallScope.task(usage.getTaskId()),
            modelProperties.getModel(), null, usage.getModelRequestNumber());
        call.start();
        finishMain(call, usage);
    }

    /** 1、确认调用已发起；2、原子确认终态；3、提交完整元数据，旧用量写入不再重复转发。 */
    public void finishMain(ObservedModelCall call, ModelCallUsageEntity usage) {
        if (!call.getStarted().get()) {
            return;
        }
        String status = "FAILED".equals(usage.getStatus()) && usage.getErrorType() != null
            && usage.getErrorType().contains("Timeout") ? "TIMEOUT" : usage.getStatus();
        if (!call.acceptTerminal(status)) {
            return;
        }
        enqueue(call, status, usage.getPromptTokens(), usage.getCompletionTokens(), usage.getTotalTokens(),
            usage.getFirstTokenDurationMs(), usage.getDurationMs(), usage.getStartedAt());
    }

    /** 取消已发起主调用时保留远端结果未知，禁止自动重放。 */
    public void cancelMain(String taskId, int round) {
        ObservedModelCall call = new ObservedModelCall(ModelCallScope.task(taskId),
            modelProperties.getModel(), null, round);
        call.start();
        enqueue(call, "UNKNOWN", null, null, null, null, null, null);
    }

    /** 供应商响应在适配边界直接读取用量，辅助调用不再遗失 Token。 */
    public ChatResponse invoke(ObservedModelCall call, Supplier<ChatResponse> operation) {
        if (call.getFinished().get() || Thread.currentThread().isInterrupted()) {
            throw new java.util.concurrent.CancellationException("模型调用在发起前已取消");
        }
        call.start();
        if (call.getFinished().get()) {
            throw new java.util.concurrent.CancellationException("模型调用在发起前已取消");
        }
        enqueue(call, "RUNNING", null, null, null, null, null, null);
        try {
            ChatResponse response = operation.get();
            call.response(response);
            Usage usage = response == null || response.getMetadata() == null ? null : response.getMetadata().getUsage();
            complete(call, "SUCCEEDED", usage);
            return response;
        } catch (RuntimeException exception) {
            complete(call, Thread.currentThread().isInterrupted() ? "UNKNOWN" : "FAILED", null);
            throw exception;
        }
    }

    /** 已发起的调用取消后远端结果不确定；未发起的排队任务不计入模型调用样本。 */
    public void cancel(ObservedModelCall call) {
        if (call.getStarted().get()) {
            complete(call, "UNKNOWN", null);
        } else {
            call.getFinished().set(true);
        }
    }

    /** 原子确认首次终态，并从供应商元数据提取用量。 */
    private void complete(ObservedModelCall call, String status, Usage usage) {
        if (!call.acceptTerminal(status)) {
            return;
        }
        Long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - call.getStartedNanos());
        enqueue(call, status, usage == null ? null : usage.getPromptTokens(),
            usage == null ? null : usage.getCompletionTokens(), usage == null ? null : usage.getTotalTokens(),
            null, elapsed, null);
    }

    /** 传入值均为本调用不可变快照，晚到的开始事件不能覆盖已确认终态。 */
    private void enqueue(ObservedModelCall call, String status, Integer input, Integer output, Integer total,
        Long first, Long duration, Instant actualStart) {
        Instant started = actualStart == null ? call.getStartedAt() : actualStart;
        Instant completed = "RUNNING".equals(status) ? null : Instant.now();
        String version = call.getModelVersion();
        executor.observe(() -> writeModel(call, status, input, output, total, first, duration,
            started, completed, version));
    }

    /** 按唯一调用标识合并脱敏事实，晚到事件不能覆盖已确认结果。 */
    private void writeModel(ObservedModelCall call, String status, Integer input, Integer output, Integer total,
        Long first, Long duration, Instant started, Instant completed, String version) {
        Map<String, Object> scope = resolve(call.getScope());
        String sql = "INSERT INTO model_call_observation(call_id,tenant_id,conversation_id,task_id,"
            + "model_round,purpose,"
            + "provider,model,prompt_hash,status,usage_source,prompt_tokens,completion_tokens,total_tokens,"
            + "first_text_ms,duration_ms,error_class,started_at,completed_at,updated_at,"
            + "mode_snapshot,config_hash,model_version) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) "
            + "ON DUPLICATE KEY UPDATE completed_at=IF(status IN ('RUNNING','PENDING') "
            + "OR (status='UNKNOWN' AND VALUES(status) IN ('SUCCEEDED','FAILED','TIMEOUT')),"
            + "COALESCE(VALUES(completed_at),completed_at),completed_at),status=IF(status IN ('RUNNING','PENDING') "
            + "OR (status='UNKNOWN' AND VALUES(status) IN ('SUCCEEDED','FAILED','TIMEOUT')),VALUES(status),status),"
            + "usage_source=IF(VALUES(usage_source)='PROVIDER','PROVIDER',usage_source),"
            + "prompt_tokens=COALESCE(VALUES(prompt_tokens),prompt_tokens),"
            + "completion_tokens=COALESCE(VALUES(completion_tokens),completion_tokens),"
            + "total_tokens=COALESCE(VALUES(total_tokens),total_tokens),"
            + "first_text_ms=COALESCE(VALUES(first_text_ms),first_text_ms),"
            + "duration_ms=COALESCE(VALUES(duration_ms),duration_ms),"
            + "error_class=IF(status=VALUES(status),VALUES(error_class),error_class),"
            + "started_at=LEAST(started_at,VALUES(started_at)),"
            + "prompt_hash=COALESCE(prompt_hash,VALUES(prompt_hash)),"
            + "config_hash=COALESCE(config_hash,VALUES(config_hash)),"
            + "mode_snapshot=COALESCE(mode_snapshot,VALUES(mode_snapshot)),"
            + "model_version=COALESCE(VALUES(model_version),model_version),updated_at=VALUES(updated_at)";
        jdbc.update(sql, call.getId(), scope.get("tenant_id"), scope.get("conversation_id"),
            call.getScope().getTaskId(),
            call.getRound(), call.getScope().getPurpose(),
            call.getProvider() == null ? modelProperties.getProvider() : call.getProvider(), call.getModel(),
            call.getPromptHash(), status, input == null && output == null ? "UNAVAILABLE" : "PROVIDER", input, output,
            total, first, duration, errorClass(status), Timestamp.from(started),
            completed == null ? null : Timestamp.from(completed),
            Timestamp.from(Instant.now()), scope.get("mode_snapshot"), call.getConfigHash(), version);
        prices.recordPrice(call.getId());
    }

    /** 错误分类保持有限集合，不保留供应商异常消息中的请求正文。 */
    private String errorClass(String status) {
        return switch (status) {
            case "FAILED" -> "MODEL_ERROR";
            case "TIMEOUT" -> "MODEL_TIMEOUT";
            case "UNKNOWN" -> "REMOTE_RESULT_UNKNOWN";
            default -> null;
        };
    }

    /**
     * 1、任务已经终态且超过写入宽限期；2、无任务辅助调用超过配置最大耗时；
     * 3、仅标记远端结果未知，不重新发起调用。
     */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 30000)
    public void recoverUnknownCalls() {
        Instant now = Instant.now();
        long timeout = Math.max(executionProperties.getRequestTimeout().toSeconds(),
            executionProperties.getStreamTimeout().toSeconds());
        executor.observe(() -> jdbc.update("UPDATE model_call_observation m LEFT JOIN agent_task t ON t.id=m.task_id "
            + "SET m.status='UNKNOWN',m.error_class='REMOTE_RESULT_UNKNOWN',m.completed_at=?,m.updated_at=? "
            + "WHERE m.status='RUNNING' AND ((t.status<>'RUNNING' AND t.completed_at<?) "
            + "OR (m.task_id IS NULL AND m.started_at<?))", Timestamp.from(now), Timestamp.from(now),
            Timestamp.from(now.minusSeconds(30)), Timestamp.from(now.minusSeconds(timeout + 60))));
    }

    /** 辅助调用来源由可信业务对象解析，不接受浏览器直接决定观测租户。 */
    private Map<String, Object> resolve(ModelCallScope scope) {
        List<Map<String, Object>> rows;
        if (scope.getTaskId() != null) {
            rows = jdbc.queryForList("SELECT tenant_id,conversation_id,mode_snapshot FROM agent_task WHERE id=?",
                scope.getTaskId());
        } else if (scope.getConversationId() != null) {
            rows = jdbc.queryForList("SELECT tenant_id,id AS conversation_id,mode AS mode_snapshot "
                + "FROM conversation WHERE id=?",
                scope.getConversationId());
        } else if (scope.getProblemId() != null) {
            rows = jdbc.queryForList("SELECT p.tenant_id,p.conversation_id,c.mode AS mode_snapshot FROM problem p "
                + "JOIN conversation c ON c.id=p.conversation_id AND c.tenant_id=p.tenant_id WHERE p.id=?",
                scope.getProblemId());
        } else {
            if (scope.getTenantId() == null) {
                throw new IllegalArgumentException("模型观测缺少可信来源");
            }
            return Map.of("tenant_id", scope.getTenantId());
        }
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("模型观测来源不存在");
        }
        if (scope.getTenantId() != null && !scope.getTenantId().equals(rows.get(0).get("tenant_id"))) {
            throw new IllegalArgumentException("模型观测来源租户不一致");
        }
        return rows.get(0);
    }

    /** 进入阶段时立即提交RUNNING事实，业务主线程不等待观测存储。 */
    public ObservedStage startStage(String taskId, String type, Integer modelRound) {
        if (taskId == null) {
            return null;
        }
        ObservedStage stage = new ObservedStage(taskId, type, modelRound, null);
        recordStage(stage, "RUNNING", null, null, null, null, null, null);
        return stage;
    }

    /** 阶段完成、失败或取消只确认一次，保留同一节点和实际端点。 */
    public void finishStage(ObservedStage stage, String status, String errorClass) {
        finishContext(stage, status, errorClass, null, null, null);
    }

    /** 1、原子确认终态；2、计算单调耗时；3、连同上下文估值异步保存同一节点。 */
    public void finishContext(ObservedStage stage, String status, String errorClass, Integer before,
        Integer after, Integer budget) {
        if (stage == null || !stage.finish()) {
            return;
        }
        long duration = TimeUnit.NANOSECONDS.toMillis(Math.max(0L, System.nanoTime() - stage.getStartedNanos()));
        recordStage(stage, status, duration, Instant.now(), errorClass, before, after, budget);
    }

    /** 未触发压缩只保留预算观察，不制造压缩开始、结束或零耗时执行。 */
    public void contextNotApplied(String taskId, Integer modelRound, int before, int budget) {
        if (taskId != null) {
            ObservedStage stage = new ObservedStage(java.util.UUID.randomUUID().toString(), taskId,
                "CONTEXT_COMPRESS", modelRound, null, null);
            recordStage(stage, "NOT_APPLICABLE", null, null, null, before, before, budget);
        }
    }

    /** 方法阶段只保存分类与耗时，无法关联的来源产生缺口计数而不猜测任务。 */
    public void stage(String taskId, String type, String status, long durationMs) {
        stage(taskId, type, status, durationMs, null, null);
    }

    /** 兼容显式端点，未提供实际时间时保持为空，不从耗时倒推。 */
    public void stage(String taskId, String type, String status, long durationMs,
        Instant startedAt, Instant completedAt) {
        if (taskId != null) {
            ObservedStage stage = new ObservedStage(java.util.UUID.randomUUID().toString(), taskId,
                type, null, null, startedAt);
            recordStage(stage, status, durationMs, completedAt, null, null, null, null);
        }
    }

    /** 兼容旧预算采集入口，不为未知历史关联编造模型轮次。 */
    public void context(String taskId, String status, long durationMs, int before, Integer after, int budget) {
        context(taskId, status, durationMs, before, after, budget, null, null);
    }

    /** 保留明确端点与估值，新的执行入口使用startStage和finishContext保存完整生命周期。 */
    public void context(String taskId, String status, long durationMs, int before, Integer after, int budget,
        Instant startedAt, Instant completedAt) {
        if (taskId != null) {
            ObservedStage stage = new ObservedStage(java.util.UUID.randomUUID().toString(), taskId,
                "CONTEXT_COMPRESS", null, null, startedAt);
            recordStage(stage, status, durationMs, completedAt, null, before, after, budget);
        }
    }

    /**
     * 1、保存稳定节点和实际端点；2、终态可先于开始落库；3、已确认终态不被晚到写入覆盖。
     * 状态字段最后更新，保证其他列的条件始终读取本次更新前的状态。
     */
    private void recordStage(ObservedStage stage, String status, Long duration, Instant completed,
        String errorClass, Integer before, Integer after, Integer budget) {
        Instant now = Instant.now();
        Instant created = stage.getStartedAt() == null ? now : stage.getStartedAt();
        executor.observe(() -> jdbc.update("INSERT INTO task_stage_observation"
            + "(tenant_id,task_id,node_id,stage_type,status,model_round,tool_call_id,duration_ms,"
            + "token_before,token_after,token_budget,error_class,created_at,started_at,completed_at,updated_at) "
            + "SELECT tenant_id,id,?,?,?,?,?,?,?,?,?,?,?,?,?,? FROM agent_task WHERE id=? "
            + "ON DUPLICATE KEY UPDATE started_at=COALESCE(task_stage_observation.started_at,VALUES(started_at)),"
            + "duration_ms=IF(task_stage_observation.status='RUNNING',VALUES(duration_ms),"
            + "task_stage_observation.duration_ms),"
            + "token_before=IF(task_stage_observation.status='RUNNING',VALUES(token_before),"
            + "task_stage_observation.token_before),"
            + "token_after=IF(task_stage_observation.status='RUNNING',VALUES(token_after),"
            + "task_stage_observation.token_after),"
            + "token_budget=IF(task_stage_observation.status='RUNNING',VALUES(token_budget),"
            + "task_stage_observation.token_budget),"
            + "error_class=IF(task_stage_observation.status='RUNNING',VALUES(error_class),"
            + "task_stage_observation.error_class),"
            + "completed_at=IF(task_stage_observation.status='RUNNING',VALUES(completed_at),"
            + "task_stage_observation.completed_at),"
            + "updated_at=IF(task_stage_observation.status='RUNNING',VALUES(updated_at),"
            + "task_stage_observation.updated_at),"
            + "status=IF(task_stage_observation.status='RUNNING',VALUES(status),task_stage_observation.status)",
            stage.getNodeId(), stage.getType(), status,
            stage.getModelRound(), stage.getToolCallId(), duration, before, after, budget, errorClass,
            timestamp(created), timestamp(stage.getStartedAt()), timestamp(completed), timestamp(now),
            stage.getTaskId()));
    }

    /** 与任务创建共用事务，模式属于任务事实而不是可变化的会话当前值。 */
    public void taskCreated(String taskId, String mode) {
        jdbc.update("UPDATE agent_task SET mode_snapshot=? WHERE id=?", mode, taskId);
    }

    /** 与状态变更共用事务，历史样本不从当前状态反推，也不回填虚构迁移。 */
    public void problemChanged(String tenant, String problem, String task, String before, String after, Instant at) {
        if (!java.util.Objects.equals(before, after)) {
            jdbc.update("INSERT INTO problem_status_observation"
                + "(tenant_id,problem_id,task_id,old_status,new_status,created_at) VALUES(?,?,?,?,?,?)",
                tenant, problem, task, before, after, Timestamp.from(at));
        }
    }

    /** 屏障完成必须来自结果汇聚后的入口，不能由工具最晚结束时间推断回填成功。 */
    public void batch(String taskId, int batchNo, int planned, Instant started, long duration, boolean appended) {
        executor.observe(() -> jdbc.update("INSERT INTO tool_batch_observation"
            + "(tenant_id,task_id,batch_no,planned_count,barrier_status,started_at,completed_at,duration_ms) "
            + "SELECT tenant_id,id,?,?,?,?,?,? FROM agent_task WHERE id=? ON DUPLICATE KEY UPDATE "
            + "barrier_status=VALUES(barrier_status),completed_at=VALUES(completed_at),duration_ms=VALUES(duration_ms)",
            batchNo, planned, appended ? "APPENDED" : "STOPPED", Timestamp.from(started),
            Timestamp.from(Instant.now()), duration, taskId));
    }

    /** 1、确认检索实际执行；2、提取安全数量；3、从工具持久化事实关联轮次、端点和结果。 */
    public void search(String taskId, com.aiagent.agent.tool.model.ToolExecutionResult result) {
        String type = switch (result.getToolName()) {
            case "rag.search_knowledge" -> "KNOWLEDGE_SEARCH";
            case "findServiceEntry" -> "SERVICE_ENTRY_SEARCH";
            default -> null;
        };
        if (type == null || result.getAttempts() == 0) {
            return;
        }
        Integer count = searchResultCount(result);
        String nodeId = "search:" + ObservationCrypto.hash(taskId + "|" + result.getToolCallId()).substring(0, 56);
        executor.observe(() -> jdbc.update("INSERT INTO task_stage_observation"
            + "(tenant_id,task_id,node_id,stage_type,status,model_round,tool_call_id,duration_ms,"
            + "result_count,error_class,created_at,started_at,completed_at,updated_at) "
            + "SELECT t.tenant_id,x.task_id,?,?,x.status,x.batch_no,x.tool_call_id,x.duration_ms,?,x.error_type,"
            + "COALESCE(x.started_at,x.created_at),x.started_at,x.completed_at,? FROM tool_execution x "
            + "JOIN agent_task t ON t.id=x.task_id WHERE x.task_id=? AND x.tool_call_id=? "
            + "AND x.status NOT IN ('PENDING','RUNNING') "
            + "ON DUPLICATE KEY UPDATE node_id=node_id", nodeId, type, count, timestamp(Instant.now()),
            taskId, result.getToolCallId()));
    }

    /** 只读取明确的数组数量，成功但数量未知时保持空值，不当作空结果。 */
    private Integer searchResultCount(com.aiagent.agent.tool.model.ToolExecutionResult result) {
        Integer count = result.getStatus() == com.aiagent.agent.tool.model.ToolResultStatus.SUCCESS_NO_DATA ? 0 : null;
        tools.jackson.databind.JsonNode data = result.getResult();
        if (result.isSuccess() && data != null) {
            tools.jackson.databind.JsonNode items = data.isArray() ? data : data.get("items");
            return items != null && items.isArray() ? items.size() : count;
        }
        return count;
    }

    /** 读取本实例启动后的采集缺口计数，供来源完整度提示。 */
    public long writeFailures() {
        io.micrometer.core.instrument.Counter counter = registry.find("app.observation.write.failed").counter();
        return counter == null ? 0 : (long) counter.count();
    }

    /** 空端点必须保留为空，避免兼容旧调用时制造虚构时间。 */
    private Timestamp timestamp(Instant value) {
        return value == null ? null : Timestamp.from(value);
    }
}
