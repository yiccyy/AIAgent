package com.aiagent.agent.task.service;

import com.aiagent.agent.config.properties.AppProperties.AgentTaskProperties;
import com.aiagent.agent.config.properties.AppProperties.AgentPromptProperties;
import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.conversation.entity.ConversationEntity;
import com.aiagent.agent.conversation.entity.ConversationMessageEntity;
import com.aiagent.agent.conversation.enums.ConversationMode;
import com.aiagent.agent.conversation.enums.ConversationStatus;
import com.aiagent.agent.conversation.enums.ConversationTitleSource;
import com.aiagent.agent.conversation.enums.MessageRole;
import com.aiagent.agent.conversation.enums.MessageStatus;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.conversation.service.ConversationEventPersistenceService;
import com.aiagent.agent.problem.entity.ProblemEntity;
import com.aiagent.agent.problem.enums.ProblemAction;
import com.aiagent.agent.problem.enums.ProblemStage;
import com.aiagent.agent.problem.enums.ProblemStatus;
import com.aiagent.agent.task.api.CreateTaskRequest;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.enums.TaskOutcome;
import com.aiagent.agent.task.enums.TaskStatus;
import com.aiagent.agent.task.model.TaskResult;
import com.aiagent.agent.task.model.TaskStartResult;
import com.aiagent.agent.observability.HarnessLog;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import reactor.core.publisher.Mono;

/**
 * 负责任务整体的数据库状态、执行权和事务收尾。
 *
 * <p>本类不决定工具正常执行时的生命周期状态；任务收尾事务中涉及工具记录时，</p>
 * <p>统一交给 {@link ToolExecutionLifecycleService}，但不重新开启事务，也不调用外部工具。</p>
 */
@Service
@RequiredArgsConstructor
public class AgentTaskPersistenceService {

    private static final int DEFAULT_TITLE_CODE_POINTS = 30;

    private final ConversationMapper conversationMapper;
    private final DatabaseOperationExecutor databaseOperationExecutor;
    private final TransactionTemplate transactionTemplate;
    private final AgentPromptProperties promptProperties;
    private final AgentTaskProperties taskProperties;
    private final ToolExecutionLifecycleService toolExecutionLifecycleService;
    private final Clock clock;
    private final ConversationEventPersistenceService conversationEventPersistenceService;
    private com.aiagent.agent.observability.management.RuntimeObservationRecorder observationRecorder;

    /** 事务内的模式和状态历史与业务事实一并提交，关闭观测时不访问新增表。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setObservationRecorder(
        com.aiagent.agent.observability.management.RuntimeObservationRecorder recorder) {
        this.observationRecorder = recorder;
    }

    /**
     * 创建任务及其用户、助手消息占位，保证同一幂等请求不会重复启动 Agent。
     *
     * 创建步骤：1、锁定会话并校验重复请求；2、确认会话和上一条消息；
     * 3、创建系统、用户和助手消息；4、创建任务并标记会话正在执行。
     */
    public Mono<TaskStartResult> createTaskReactive(UserRequestContext userContext, String conversationId,
        CreateTaskRequest request, String idempotencyKey) {
        validateTaskRequest(request, idempotencyKey);
        return databaseOperationExecutor.executeReactive(() -> Objects.requireNonNull(
            transactionTemplate.execute(status ->
            createTaskInTransaction(userContext, conversationId, request, idempotencyKey))));
    }

    /** 创建任务；事务只包含本地数据库写入，外部调用均在事务外。 */
    public TaskStartResult createTask(UserRequestContext userContext, String conversationId,
        CreateTaskRequest request, String idempotencyKey) {
        validateTaskRequest(request, idempotencyKey);
        return databaseOperationExecutor.execute(() -> Objects.requireNonNull(transactionTemplate.execute(status ->
            createTaskInTransaction(userContext, conversationId, request, idempotencyKey))));
    }

    /**
     * 持久化任务最终结果和消息状态，使任务、工具审计和会话历史在同一终态收敛。
     *
     * 完成步骤：1、由工具生命周期服务保存工具记录；2、完成用户和助手消息；
     * 3、保存任务结果；4、清除会话的执行中标记。
     */
    public Mono<Void> finishTaskReactive(TaskStartResult taskStartResult, TaskResult taskResult) {
        return databaseOperationExecutor.executeReactive(() -> {
            transactionTemplate.executeWithoutResult(status ->
                finishTaskInTransaction(taskStartResult, taskResult, true));
            return true;
        }).then();
    }

    /** 保存任务终态；外部模型、工具和缓存都在事务外完成。 */
    public boolean finishTask(TaskStartResult taskStartResult, TaskResult taskResult) {
        return databaseOperationExecutor.execute(() -> Boolean.TRUE.equals(transactionTemplate.execute(status ->
            finishTaskInTransaction(taskStartResult, taskResult, true))));
    }

    /** 1、确认任务属于当前用户；2、记录取消请求供执行实例检查。 */
    public Mono<Void> requestCancellationReactive(UserRequestContext userContext, String taskId) {
        return databaseOperationExecutor.executeReactive(() -> {
            int changed = conversationMapper.requestTaskCancellation(taskId, userContext.tenantId(),
                userContext.userId(), clock.instant());
            requireSingleChange(changed, "任务不存在或已经结束");
            HarnessLog.event("TASK_CANCEL_REQUESTED", taskId).info();
            return true;
        }).then();
    }

    /** 记录取消请求，供任务取消入口直接返回处理结果。 */
    public void requestCancellation(UserRequestContext userContext, String taskId) {
        databaseOperationExecutor.execute(() -> {
            int changed = conversationMapper.requestTaskCancellation(taskId, userContext.tenantId(),
                userContext.userId(), clock.instant());
            requireSingleChange(changed, "任务不存在或已经结束");
            return true;
        });
    }

    /** 1、计算新的心跳失效时间；2、只更新正在执行的任务。 */
    public Mono<Boolean> refreshTaskHeartbeatReactive(String taskId) {
        return databaseOperationExecutor.executeReactive(() -> {
            Instant now = clock.instant();
            return conversationMapper.refreshTaskHeartbeat(taskId,
                now.plus(taskProperties.getHeartbeatTimeout()), now) == 1;
        });
    }

    /**
     * 功能：尝试获取任务执行权，保证同一任务同一时间只有一个实例访问模型。
     * 输入：任务编号和当前实例编号。
     * 输出：数据库原子更新成功返回 true；任务已被其他实例执行返回 false。
     * 执行步骤：1、计算新的心跳时间；2、在数据库中校验任务状态；
     * 3、成功更新当前执行实例并返回结果。
     */
    public Mono<Boolean> tryGetTaskExecutionPermissionReactive(String taskId, String executorId) {
        return databaseOperationExecutor.executeReactive(() -> {
            Instant now = clock.instant();
            return conversationMapper.tryGetTaskExecutionPermission(taskId, executorId,
                now.plus(taskProperties.getHeartbeatTimeout()), now) == 1;
        });
    }

    /** 取得任务执行权，防止多实例同时调用同一任务。 */
    public boolean tryGetTaskExecutionPermission(String taskId, String executorId) {
        return databaseOperationExecutor.execute(() -> {
            Instant now = clock.instant();
            return conversationMapper.tryGetTaskExecutionPermission(taskId, executorId,
                now.plus(taskProperties.getHeartbeatTimeout()), now) == 1;
        });
    }

    /** 1、携带实例和执行版本；2、执行权失效时返回 false，阻止旧实例继续运行。 */
    public Mono<Boolean> refreshTaskExecutionReactive(String taskId, String executorId, long executionVersion) {
        return databaseOperationExecutor.executeReactive(() -> {
            Instant now = clock.instant();
            return conversationMapper.refreshTaskExecution(taskId, executorId, executionVersion,
                now.plus(taskProperties.getHeartbeatTimeout()), now) == 1;
        });
    }

    /** 刷新任务执行权，返回 false 表示当前实例已失去继续写入资格。 */
    public boolean refreshTaskExecution(String taskId, String executorId, long executionVersion) {
        return databaseOperationExecutor.execute(() -> {
            Instant now = clock.instant();
            return conversationMapper.refreshTaskExecution(taskId, executorId, executionVersion,
                now.plus(taskProperties.getHeartbeatTimeout()), now) == 1;
        });
    }

    /** 1、保存当前部分回答；2、任务异常退出时仍可保留最近输出。 */
    public Mono<Void> savePartialAnswerReactive(String taskId, Long assistantMessageId, String content) {
        return databaseOperationExecutor.executeReactive(() -> {
            conversationMapper.savePartialAssistantMessage(assistantMessageId, taskId, content);
            return true;
        }).then();
    }

    /** 1、事务内锁定任务；2、校验执行权；3、保存部分回答，阻止旧实例回写。 */
    public Mono<Void> savePartialAnswerReactive(String taskId, Long assistantMessageId, String content,
        String executorId, long executionVersion) {
        return databaseOperationExecutor.executeReactive(() -> {
            transactionTemplate.executeWithoutResult(status -> {
                AgentTaskEntity task = conversationMapper.lockTask(taskId);
                if (task == null || !TaskStatus.RUNNING.name().equals(task.getStatus())
                    || !executorId.equals(task.getCurrentExecutorId())
                    || executionVersion != task.getExecutionVersion()) {
                    throw AgentException.conflict("当前实例已经失去任务执行权");
                }
                conversationMapper.savePartialAssistantMessage(assistantMessageId, taskId, content);
            });
            return true;
        }).then();
    }

    /** 保存部分回答，并在写入前再次校验执行权。 */
    public void savePartialAnswer(String taskId, Long assistantMessageId, String content,
        String executorId, long executionVersion) {
        databaseOperationExecutor.execute(() -> {
            transactionTemplate.executeWithoutResult(status -> {
                AgentTaskEntity task = conversationMapper.lockTask(taskId);
                if (task == null || !TaskStatus.RUNNING.name().equals(task.getStatus())
                    || !executorId.equals(task.getCurrentExecutorId())
                    || executionVersion != task.getExecutionVersion()) {
                    throw AgentException.conflict("当前实例已经失去任务执行权");
                }
                conversationMapper.savePartialAssistantMessage(assistantMessageId, taskId, content);
            });
            return true;
        });
    }

    /**
     * 处理步骤：1、锁定疑似失联任务并再次确认；2、把任务和部分回答标记为失败；
     * 3、不让失败消息进入后续上下文；4、清除会话的执行中标记。
     */
    public Mono<Boolean> failUnresponsiveTaskReactive(String taskId) {
        return databaseOperationExecutor.executeReactive(() -> Objects.requireNonNull(
            transactionTemplate.execute(status -> {
            AgentTaskEntity task = conversationMapper.lockTask(taskId);
            if (!isUnresponsive(task)) {
                return false;
            }
            ConversationMessageEntity assistant = conversationMapper.findMessage(
                task.getConversationId(), task.getAssistantMessageId());
            String partialAnswer = assistant == null ? "" : assistant.getContent();
            TaskResult taskResult = new TaskResult(TaskStatus.INTERRUPTED.name(),
                partialAnswer, task.getModelRequestCount(), "TASK_HEARTBEAT_TIMEOUT",
                "任务执行实例已失联，请重新提交消息继续排查", List.of());
            if (partialAnswer.isBlank()) {
                taskResult = new TaskResult(TaskStatus.INTERRUPTED.name(),
                    "任务执行实例已失联，未形成完整回答，请重新提交消息继续排查。",
                    task.getModelRequestCount(), "TASK_HEARTBEAT_TIMEOUT",
                    "任务执行实例已失联，请重新提交消息继续排查", List.of());
            }
            finishTaskInTransaction(TaskStartResult.created(task, null, null, null), taskResult, false);
            return true;
        })));
    }

    /** 收敛已失联任务，只有再次确认心跳过期才会修改任务终态。 */
    public boolean failUnresponsiveTask(String taskId) {
        return databaseOperationExecutor.execute(() -> Objects.requireNonNull(
            transactionTemplate.execute(status -> {
            AgentTaskEntity task = conversationMapper.lockTask(taskId);
            if (!isUnresponsive(task)) {
                return false;
            }
            ConversationMessageEntity assistant = conversationMapper.findMessage(
                task.getConversationId(), task.getAssistantMessageId());
            String partialAnswer = assistant == null ? "" : assistant.getContent();
            TaskResult taskResult = new TaskResult(TaskStatus.INTERRUPTED.name(), partialAnswer,
                task.getModelRequestCount(), "TASK_HEARTBEAT_TIMEOUT",
                "任务执行实例已失联，请重新提交消息继续排查", List.of());
            if (partialAnswer.isBlank()) {
                taskResult = new TaskResult(TaskStatus.INTERRUPTED.name(),
                    "任务执行实例已失联，未形成完整回答，请重新提交消息继续排查。",
                    task.getModelRequestCount(), "TASK_HEARTBEAT_TIMEOUT",
                    "任务执行实例已失联，请重新提交消息继续排查", List.of());
            }
            finishTaskInTransaction(TaskStartResult.created(task, null, null, null), taskResult, false);
            return true;
        })));
    }

    /** 1、检查任务是否仍在执行；2、检查执行租约是否已经超过允许时间；
     * 3、兼容缺失截止时间的旧数据。 */
    private boolean isUnresponsive(AgentTaskEntity task) {
        if (task == null || !TaskStatus.RUNNING.name().equals(task.getStatus())) {
            return false;
        }
        Instant deadline = effectiveExecutionDeadline(task);
        // 运行中任务没有任何截止时间时无法证明仍持有执行权，必须进入失联收口，
        // 避免永久 RUNNING。
        return deadline == null || deadline.isBefore(clock.instant());
    }

    /**
     * 计算任务执行权的有效截止时间，用于失联检测和旧实例回收。
     *
     * 计算步骤：1、读取执行权和心跳截止时间；2、取更早时间判断失联；
     * 3、兼容旧任务数据。
     *
     * 取更早时间是因为旧数据或部分更新可能只改变其中一个字段，
     * 取更早时间可以避免已失联任务被错误地继续保留在 RUNNING 状态。
     */
    private Instant effectiveExecutionDeadline(AgentTaskEntity task) {
        Instant executionDeadline = task.getExecutionDeadlineAt();
        Instant heartbeatDeadline = task.getHeartbeatDeadlineAt();
        if (executionDeadline == null) {
            return heartbeatDeadline;
        }
        if (heartbeatDeadline == null) {
            return executionDeadline;
        }
        return executionDeadline.isBefore(heartbeatDeadline) ? executionDeadline : heartbeatDeadline;
    }

    /** 1、事务内再次检查重复请求；2、创建消息与任务。 */
    private TaskStartResult createTaskInTransaction(UserRequestContext userContext,
        String conversationId, CreateTaskRequest request, String idempotencyKey) {
        ConversationEntity conversation = conversationMapper.lockConversation(
            conversationId, userContext.tenantId(), userContext.userId());
        if (conversation == null) {
            throw AgentException.notFound("会话不存在");
        }
        // 先锁会话再检查幂等键，保证同时到达的重试看到第一笔事务的结果。
        AgentTaskEntity existingTask = conversationMapper.findTaskByIdempotency(conversationId, idempotencyKey);
        if (existingTask != null) {
            if (!TaskRequestHash.calculate(request).equals(existingTask.getRequestHash())) {
                throw AgentException.conflict("Idempotency-Key 已用于其他任务请求");
            }
            return TaskStartResult.existing(existingTask);
        }
        ensureConversationAvailable(conversation);
        boolean titleGenerationNeeded = conversation.getNextSequence() == 1
            && ConversationTitleSource.DEFAULT.name().equals(conversation.getTitleSource());
        validateCurrentProblem(conversation, request.currentProblemId());
        validatePreviousAssistantMessage(conversationId, request.previousAssistantMessageId());
        String taskId = UUID.randomUUID().toString();
        Instant now = clock.instant();
        ProblemEntity problem = prepareProblem(userContext, conversation, request.content(),
            request.problemAction(), now);
        activateTask(conversation, taskId, problem == null ? null : problem.getId(), request.content(), now);
        ConversationMode mode = ConversationMode.valueOf(conversation.getMode());
        String systemPrompt = promptProperties.getSystemPrompt(mode);
        return insertTaskAndMessages(userContext, conversation, problem, request, idempotencyKey, taskId,
            systemPrompt, now, titleGenerationNeeded);
    }

    /** 1、写入三条基础消息；2、写入任务；3、返回后续执行所需数据。 */
    private TaskStartResult insertTaskAndMessages(UserRequestContext userContext,
        ConversationEntity conversation, ProblemEntity problem, CreateTaskRequest request, String idempotencyKey,
        String taskId, String systemPrompt, Instant now, boolean titleGenerationNeeded) {
        String conversationId = conversation.getId();
        String problemId = problem == null ? null : problem.getId();
        ConversationMessageEntity systemMessage = insertCompletedMessage(conversationId, problemId,
            conversation.getNextSequence(), taskId, null, MessageRole.SYSTEM,
            systemPrompt, now);
        ConversationMessageEntity userMessage = insertCompletedMessage(conversationId, problemId,
            conversation.getNextSequence() + 1, taskId, request.previousAssistantMessageId(),
            MessageRole.USER, request.content().trim(), now);
        ConversationMessageEntity assistantMessage = insertPendingAssistant(conversationId, problemId,
            conversation.getNextSequence() + 2, taskId, userMessage.getId(), now);
        AgentTaskEntity task = insertTask(userContext, conversationId,
            problem == null ? null : problem.getId(), idempotencyKey,
            taskId, userMessage.getId(), assistantMessage.getId(), request, systemPrompt, now);
        conversationEventPersistenceService.appendUserEventInCurrentTransaction(task, userMessage.getContent());
        logAfterCommit(HarnessLog.event("TASK_CREATED", taskId).field("conversationId", conversationId)
            .field("mode", conversation.getMode()), false);
        return TaskStartResult.created(task, ConversationMode.valueOf(conversation.getMode()),
            systemMessage, userMessage, assistantMessage, titleGenerationNeeded);
    }

    /**
     * 收敛步骤：1、锁定任务并校验执行权；2、收敛工具和 Problem；
     * 3、完成消息、任务和会话标记；4、提交成功后打印终态，避免回滚被误统计为完成。
     */
    private boolean finishTaskInTransaction(TaskStartResult taskStartResult, TaskResult taskResult,
        boolean checkExecutor) {
        AgentTaskEntity task = taskStartResult.task();
        AgentTaskEntity currentTask = conversationMapper.lockTask(task.getId());
        if (currentTask == null || !TaskStatus.RUNNING.name().equals(currentTask.getStatus())) {
            return false;
        }
        validateFinishAuthority(task, currentTask, checkExecutor);
        validateTaskOutcome(currentTask, taskResult);
        Instant now = clock.instant();
        taskResult.toolExecutions().forEach(result ->
            toolExecutionLifecycleService.saveCompletedExecutionInCurrentTransaction(currentTask, result, now));
        toolExecutionLifecycleService.completeUnfinishedExecutionsInCurrentTransaction(currentTask.getId(), now);
        String userContent = taskStartResult.userMessage() == null
            ? "" : taskStartResult.userMessage().getContent();
        conversationEventPersistenceService.appendTaskEventsInCurrentTransaction(currentTask, userContent,
            taskResult.toolExecutions(), taskResult.assistantContent(), taskResult.status());
        updateProblemAfterTask(currentTask, taskResult, now);
        boolean succeeded = TaskStatus.COMPLETED.name().equals(taskResult.status());
        conversationMapper.updateUserMessageContextUsage(currentTask.getUserMessageId(), currentTask.getId(),
            succeeded, now);
        conversationMapper.completeAssistantMessage(currentTask.getAssistantMessageId(), currentTask.getId(),
            taskResult.assistantContent(), toMessageStatus(taskResult.status()), succeeded, now);
        completeTask(currentTask, taskResult, checkExecutor, now);
        conversationMapper.clearActiveTask(currentTask.getConversationId(), currentTask.getId(), now);
        logTaskFinished(currentTask, taskResult, now);
        return true;
    }

    /** 注册已提交终态的摘要，覆盖正常结束、启动失败、取消和失联收尾。 */
    private void logTaskFinished(AgentTaskEntity task, TaskResult result, Instant completedAt) {
        long durationMs = task.getStartedAt() == null ? -1
            : Math.max(0, java.time.Duration.between(task.getStartedAt(), completedAt).toMillis());
        HarnessLog.Entry event = HarnessLog.event("TASK_FINISHED", task.getId())
            .field("conversationId", task.getConversationId()).field("status", result.status())
            .field("outcome", result.outcome()).field("errorCode", result.errorCode())
            .field("stopReason", result.stopReason()).field("durationMs", durationMs)
            .field("modelRequestCount", result.modelRequestCount());
        logAfterCommit(event, !TaskStatus.COMPLETED.name().equals(result.status()));
    }

    /** 只在真实事务提交之后打印成功写入的事实；回滚时不会执行此回调。 */
    private void logAfterCommit(HarnessLog.Entry event, boolean warning) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                if (warning) {
                    event.warn();
                } else {
                    event.info();
                }
            }
        });
    }

    /**
     * 在持久化边界再次校验任务结果，防止调用方绕过 AgentLoop 直接改变 Problem 状态。
     * 执行步骤：1、完成任务必须携带合法结果；2、等待确认必须携带等待数据；
     * 3、RESOLVED 必须有通过证据门禁的最终原因；4、非完成任务不得携带业务结果。
     */
    private void validateTaskOutcome(AgentTaskEntity task, TaskResult result) {
        boolean completed = TaskStatus.COMPLETED.name().equals(result.status());
        if (!completed) {
            if (result.outcome() != null) {
                throw AgentException.conflict("未完成任务不能提交业务结果");
            }
            return;
        }
        TaskOutcome outcome;
        try {
            outcome = TaskOutcome.valueOf(result.outcome());
        } catch (NullPointerException | IllegalArgumentException exception) {
            throw AgentException.conflict("完成任务缺少合法业务结果");
        }
        if (outcome == TaskOutcome.NEED_USER_CONFIRMATION
            && (result.waitingData() == null || result.waitingData().isBlank())) {
            throw AgentException.conflict("等待用户确认的任务缺少等待数据");
        }
        if (result.chatResponse() && outcome != TaskOutcome.CONTINUE) {
            throw AgentException.conflict("闲聊响应只能以 CONTINUE 结果完成");
        }
        if (outcome == TaskOutcome.RESOLVED
            && !conversationMapper.hasAcceptedFinalReason(task.getId())) {
            throw AgentException.conflict("最终原因尚未通过证据门禁，不能解决 Problem");
        }
    }

    /** 1、正常结束必须匹配领取执行权的实例；2、失联收敛由恢复线程接管。 */
    private void validateFinishAuthority(AgentTaskEntity expected, AgentTaskEntity actual,
        boolean checkExecutor) {
        if (!checkExecutor || expected.getCurrentExecutorId() == null) {
            return;
        }
        if (!expected.getCurrentExecutorId().equals(actual.getCurrentExecutorId())
            || expected.getExecutionVersion() != actual.getExecutionVersion()) {
            throw AgentException.conflict("当前实例已经失去任务执行权");
        }
    }

    /** 1、按任务结果更新状态；2、执行权存在时使用带版本条件的终态更新。 */
    private void completeTask(AgentTaskEntity task, TaskResult result, boolean checkExecutor,
        Instant now) {
        int changed;
        if (checkExecutor && task.getCurrentExecutorId() != null) {
            changed = conversationMapper.completeTaskWithExecutor(task.getId(), result.status(),
                result.modelRequestCount(), result.errorCode(), result.errorMessage(), result.outcome(),
                result.stopReason(), task.getCurrentExecutorId(), task.getExecutionVersion(), now);
        } else {
            changed = conversationMapper.completeTask(task.getId(), result.status(), result.modelRequestCount(),
                result.errorCode(), result.errorMessage(), result.outcome(), result.stopReason(), now);
        }
        requireSingleChange(changed, "任务执行权已失效，拒绝写入任务终态");
    }

    /** 1、锁定 Problem；2、根据 Task 结果选择 Problem 状态；3、保存等待确认版本。 */
    private void updateProblemAfterTask(AgentTaskEntity task, TaskResult result, Instant now) {
        if (task.getProblemId() == null) {
            return;
        }
        ProblemEntity problem = conversationMapper.lockProblem(task.getProblemId(), task.getConversationId(),
            task.getTenantId(), task.getUserId());
        if (problem == null) {
            throw AgentException.conflict("任务关联的 Problem 不存在");
        }
        String status = problemStatus(result);
        String waitingType = TaskOutcome.NEED_USER_CONFIRMATION.name().equals(result.outcome())
            ? "MODEL_CONFIRMATION" : null;
        Long waitingVersion = waitingType == null ? null : problem.getVersion() + 1;
        String currentStage = TaskOutcome.RESOLVED.name().equals(result.outcome())
            ? ProblemStage.FINISH.name() : problem.getCurrentStage();
        String conclusion = TaskOutcome.RESOLVED.name().equals(result.outcome())
            ? result.assistantContent() : null;
        int changed = conversationMapper.updateProblemAfterTask(problem.getId(), problem.getVersion(), status,
            currentStage, waitingType, waitingType == null ? null : result.waitingData(),
            waitingType == null ? null : task.getId(), waitingVersion, conclusion,
            TaskOutcome.RESOLVED.name().equals(result.outcome()) ? task.getConfidence() : null,
            TaskOutcome.RESOLVED.name().equals(result.outcome()) ? task.getNextStep() : null, now);
        requireSingleChange(changed, "Problem 状态已经变化，拒绝覆盖新的排查结果");
        recordProblemStatus(problem, task.getId(), status, now);
    }

    /** 1、用户确认等待进入 WAITING_USER；2、解决进入 RESOLVED；3、其他结果保留 OPEN。 */
    private String problemStatus(TaskResult result) {
        if (TaskOutcome.NEED_USER_CONFIRMATION.name().equals(result.outcome())) {
            return ProblemStatus.WAITING_USER.name();
        }
        if (TaskOutcome.RESOLVED.name().equals(result.outcome())) {
            return ProblemStatus.RESOLVED.name();
        }
        return ProblemStatus.OPEN.name();
    }

    /** 1、创建已完成消息；2、默认不加入后续上下文。 */
    private ConversationMessageEntity insertCompletedMessage(String conversationId, String problemId, long sequenceNo,
        String taskId, Long previousMessageId, MessageRole role, String content, Instant now) {
        ConversationMessageEntity message = new ConversationMessageEntity();
        message.setConversationId(conversationId);
        message.setSequenceNo(sequenceNo);
        message.setTaskId(taskId);
        message.setProblemId(problemId);
        message.setPreviousMessageId(previousMessageId);
        message.setRole(role.name());
        message.setStatus(MessageStatus.COMPLETED.name());
        message.setContent(content);
        message.setIncludedInContext(false);
        message.setCreatedAt(now);
        message.setCompletedAt(now);
        conversationMapper.insertMessage(message);
        return message;
    }

    /** 1、创建助手回答占位；2、任务成功前不加入后续上下文。 */
    private ConversationMessageEntity insertPendingAssistant(String conversationId, String problemId, long sequenceNo,
        String taskId, Long previousMessageId, Instant now) {
        ConversationMessageEntity message = new ConversationMessageEntity();
        message.setConversationId(conversationId);
        message.setSequenceNo(sequenceNo);
        message.setTaskId(taskId);
        message.setProblemId(problemId);
        message.setPreviousMessageId(previousMessageId);
        message.setRole(MessageRole.ASSISTANT.name());
        message.setStatus(MessageStatus.PENDING.name());
        message.setContent("");
        message.setIncludedInContext(false);
        message.setCreatedAt(now);
        conversationMapper.insertMessage(message);
        return message;
    }

    /** 1、保存任务关联信息；2、记录系统提示词内容和首次心跳失效时间。 */
    private AgentTaskEntity insertTask(UserRequestContext userContext, String conversationId, String problemId,
        String idempotencyKey, String taskId, Long userMessageId, Long assistantMessageId,
        CreateTaskRequest request, String systemPrompt, Instant now) {
        AgentTaskEntity task = createTaskEntity(userContext, conversationId, problemId, idempotencyKey, taskId,
            userMessageId, assistantMessageId, request, systemPrompt, now);
        conversationMapper.insertTask(task);
        if (observationRecorder != null) {
            observationRecorder.taskCreated(task.getId(), problemId == null ? "KNOWLEDGE" : "PROBLEM");
        }
        return task;
    }

    /** 1、填充任务基础信息；2、保存本次任务实际使用的系统提示词。 */
    private AgentTaskEntity createTaskEntity(UserRequestContext userContext, String conversationId,
        String problemId, String idempotencyKey, String taskId, Long userMessageId, Long assistantMessageId,
        CreateTaskRequest request, String systemPrompt, Instant now) {
        AgentTaskEntity task = new AgentTaskEntity();
        task.setId(taskId);
        task.setConversationId(conversationId);
        task.setProblemId(problemId);
        task.setTenantId(userContext.tenantId());
        task.setUserId(userContext.userId());
        task.setUserMessageId(userMessageId);
        task.setAssistantMessageId(assistantMessageId);
        task.setIdempotencyKey(idempotencyKey);
        task.setRequestHash(TaskRequestHash.calculate(request));
        task.setStatus(TaskStatus.RUNNING.name());
        task.setCurrentStage(problemId == null ? null : ProblemStage.INIT.name());
        task.setCheckpoint(problemId == null ? null : ProblemStage.INIT.name());
        task.setExecutionVersion(1);
        task.setExecutionDeadlineAt(now.plus(taskProperties.getHeartbeatTimeout()));
        task.setNextEventSequence(1);
        task.setQueryTimezone(normalizeTimezone(request.queryTimezone()));
        task.setQueryStartAt(request.queryStartAt());
        task.setQueryEndAt(request.queryEndAt());
        validateQueryRange(task.getQueryStartAt(), task.getQueryEndAt());
        task.setSystemPromptHash(createPromptHash(systemPrompt));
        task.setSystemPromptContent(systemPrompt);
        task.setHeartbeatDeadlineAt(now.plus(taskProperties.getHeartbeatTimeout()));
        task.setStartedAt(now);
        task.setUpdatedAt(now);
        return task;
    }

    /** 确认已锁定的会话可用且没有其他任务。 */
    private void ensureConversationAvailable(ConversationEntity conversation) {
        if (!ConversationStatus.ACTIVE.name().equals(conversation.getStatus())) {
            throw AgentException.conflict("会话当前不可执行任务");
        }
        if (conversation.getActiveTaskId() != null) {
            throw AgentException.conflict("该会话已有正在执行的任务");
        }
    }

    /** 1、读取最近完成的助手消息；2、确认请求基于最新会话内容。 */
    private void validatePreviousAssistantMessage(String conversationId, Long previousAssistantMessageId) {
        ConversationMessageEntity latest = conversationMapper.findLatestCompletedAssistantMessage(
            conversationId);
        Long latestId = latest == null ? null : latest.getId();
        if (!Objects.equals(latestId, previousAssistantMessageId)) {
            throw AgentException.conflict("previousAssistantMessageId 不是最新完成的助手消息");
        }
    }

    /** 1、生成首条问题标题；2、标记会话正在执行并预留三个消息序号。 */
    private void activateTask(ConversationEntity conversation, String taskId, String problemId, String content,
        Instant now) {
        int changed = conversationMapper.activateTask(conversation.getId(), taskId, problemId,
            truncateCodePoints(content.trim(), DEFAULT_TITLE_CODE_POINTS), now);
        requireSingleChange(changed, "该会话已有正在执行的任务");
    }

    /** 1、知识答疑不创建 Problem；2、排查模式复用或新建当前 Problem。 */
    private ProblemEntity prepareProblem(UserRequestContext userContext, ConversationEntity conversation,
        String content, String problemAction, Instant now) {
        if (!ConversationMode.PROBLEM.name().equals(conversation.getMode())) {
            return null;
        }
        ProblemAction action = parseProblemAction(problemAction);
        if (action == ProblemAction.CONTINUE && conversation.getActiveProblemId() != null) {
            ProblemEntity problem = conversationMapper.lockProblem(conversation.getActiveProblemId(),
                conversation.getId(), userContext.tenantId(), userContext.userId());
            if (problem == null) {
                throw AgentException.conflict("当前问题不存在，无法创建任务");
            }
            if (ProblemStatus.CLOSED.name().equals(problem.getStatus())) {
                throw AgentException.conflict("当前问题已经关闭，请新建问题");
            }
            if (ProblemStatus.WAITING_USER.name().equals(problem.getStatus())) {
                int changed = conversationMapper.reopenProblem(problem.getId(), problem.getVersion(), now);
                requireSingleChange(changed, "问题状态已变化，请重新提交");
                recordProblemStatus(problem, null, ProblemStatus.OPEN.name(), now);
                problem.setStatus(ProblemStatus.OPEN.name());
                problem.setWaitingType(null);
                problem.setWaitingData(null);
                problem.setWaitingTaskId(null);
                problem.setWaitingProblemVersion(null);
                problem.setVersion(problem.getVersion() + 1);
            }
            return problem;
        }
        pauseCurrentProblemIfNeeded(userContext, conversation, action, now);
        ProblemEntity problem = new ProblemEntity();
        problem.setId(UUID.randomUUID().toString());
        problem.setConversationId(conversation.getId());
        problem.setTenantId(userContext.tenantId());
        problem.setUserId(userContext.userId());
        problem.setTitle(truncateCodePoints(content.trim(), DEFAULT_TITLE_CODE_POINTS));
        problem.setStatus(ProblemStatus.OPEN.name());
        problem.setCurrentStage(ProblemStage.INIT.name());
        problem.setTimezone(ZoneId.systemDefault().getId());
        problem.setVersion(0);
        problem.setCreatedAt(now);
        problem.setUpdatedAt(now);
        conversationMapper.insertProblem(problem);
        if (observationRecorder != null) {
            observationRecorder.problemChanged(problem.getTenantId(), problem.getId(), null, null, "OPEN", now);
        }
        return problem;
    }

    /** 1、用户选择 NEW 时锁定旧 Problem；2、暂停旧问题后再创建新问题。 */
    private void pauseCurrentProblemIfNeeded(UserRequestContext userContext, ConversationEntity conversation,
        ProblemAction action, Instant now) {
        if (action != ProblemAction.NEW || conversation.getActiveProblemId() == null) {
            return;
        }
        ProblemEntity oldProblem = conversationMapper.lockProblem(conversation.getActiveProblemId(),
            conversation.getId(), userContext.tenantId(), userContext.userId());
        if (oldProblem == null || ProblemStatus.CLOSED.name().equals(oldProblem.getStatus())) {
            return;
        }
        requireSingleChange(conversationMapper.pauseProblem(oldProblem.getId(), oldProblem.getVersion(), now),
            "旧 Problem 状态已变化，请重新提交");
        recordProblemStatus(oldProblem, null, ProblemStatus.PAUSED.name(), now);
    }

    /** 状态历史仅记录真正变化的元数据，不保存问题标题、结论或用户输入。 */
    private void recordProblemStatus(ProblemEntity problem, String taskId, String status, Instant now) {
        if (observationRecorder != null) {
            observationRecorder.problemChanged(problem.getTenantId(), problem.getId(), taskId,
                problem.getStatus(), status, now);
        }
    }

    /** 1、默认继续当前 Problem；2、只接受用户明确指定的新 Problem 操作。 */
    private ProblemAction parseProblemAction(String action) {
        if (action == null || action.isBlank()) {
            return ProblemAction.CONTINUE;
        }
        try {
            return ProblemAction.valueOf(action.trim().toUpperCase());
        } catch (IllegalArgumentException exception) {
            throw AgentException.invalidRequest("problemAction 只能是 CONTINUE 或 NEW");
        }
    }

    /** 校验客户端看到的问题仍是会话当前问题，避免并发切换导致任务错误归属。 */
    private void validateCurrentProblem(ConversationEntity conversation, String currentProblemId) {
        if (currentProblemId == null || currentProblemId.isBlank()) {
            return;
        }
        String activeProblemId = conversation.getActiveProblemId();
        if (!currentProblemId.equals(activeProblemId)) {
            throw AgentException.conflict("当前问题已经变化，请刷新后重新提交");
        }
    }

    /** 1、校验问题内容；2、校验重复请求标识。 */
    private void validateTaskRequest(CreateTaskRequest request, String idempotencyKey) {
        if (request == null || request.content() == null || request.content().isBlank()) {
            throw AgentException.invalidRequest("content 不能为空");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 128) {
            throw AgentException.invalidRequest("Idempotency-Key 必填且不能超过 128 个字符");
        }
    }

    /** 1、把任务状态转换为消息状态；2、拒绝尚未完成的任务。 */
    private String toMessageStatus(String taskStatus) {
        return switch (TaskStatus.valueOf(taskStatus)) {
            case COMPLETED -> MessageStatus.COMPLETED.name();
            case CANCELLED -> MessageStatus.CANCELLED.name();
            case FAILED -> MessageStatus.FAILED.name();
            case INTERRUPTED -> MessageStatus.FAILED.name();
            case RUNNING -> throw AgentException.invalidRequest("任务尚未结束");
        };
    }

    /** 1、按 Unicode 字符计算长度；2、避免截断中文扩展字符。 */
    private String truncateCodePoints(String content, int maximum) {
        int codePointCount = content.codePointCount(0, content.length());
        int endIndex = codePointCount <= maximum ? content.length()
            : content.offsetByCodePoints(0, maximum);
        return content.substring(0, endIndex);
    }

    /** 1、计算系统提示词 SHA-256；2、保存完整哈希用于识别配置变更。 */
    private String createPromptHash(String prompt) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(prompt.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("当前 Java 环境不支持 SHA-256", exception);
        }
    }

    /** 1、固定本次查询时区；2、拒绝无法识别的时区，避免恢复后时间解释变化。 */
    private String normalizeTimezone(String timezone) {
        if (timezone == null || timezone.isBlank()) {
            return ZoneId.systemDefault().getId();
        }
        try {
            return ZoneId.of(timezone).getId();
        } catch (DateTimeException exception) {
            throw AgentException.invalidRequest("queryTimezone 不是有效时区");
        }
    }

    /** 1、校验绝对时间范围；2、禁止结束时间早于开始时间。 */
    private void validateQueryRange(LocalDateTime startAt, LocalDateTime endAt) {
        if (startAt != null && endAt != null && endAt.isBefore(startAt)) {
            throw AgentException.invalidRequest("queryEndAt 不能早于 queryStartAt");
        }
    }

    /** 1、检查数据库更新数量；2、没有更新时返回明确错误。 */
    private void requireSingleChange(int changed, String message) {
        if (changed != 1) {
            throw AgentException.conflict(message);
        }
    }
}
