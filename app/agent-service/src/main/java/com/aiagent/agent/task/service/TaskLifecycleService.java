package com.aiagent.agent.task.service;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.conversation.entity.ConversationMessageEntity;
import com.aiagent.agent.conversation.service.ConversationQueryService;
import com.aiagent.agent.task.api.CreateTaskRequest;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.enums.TaskOutcome;
import com.aiagent.agent.task.enums.TaskStatus;
import com.aiagent.agent.task.event.AgentTaskEvent;
import com.aiagent.agent.task.event.AgentTaskEventType;
import com.aiagent.agent.task.event.TaskEventService;
import com.aiagent.agent.task.event.TaskStreamEvent;
import com.aiagent.agent.task.model.TaskStartResult;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 负责排障任务的创建、事件流管理、断线续传和跨实例取消。
 *
 * <p>本类不负责构建模型上下文，也不负责运行 Agent 循环；后台执行统一交给
 * {@link AgentTaskRunner}，便于从任务执行入口直接阅读核心流程。</p>
 *
 * <p>新任务导航：startTask -> createNewTaskWithConversationLock ->
 * createTaskAndOpenEventStream -> openEventStreamAfterTaskCreation ->
 * AgentTaskRunner.runTask。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TaskLifecycleService {

    private final ConversationQueryService conversationQueryService;
    private final AgentTaskQueryService taskQueryService;
    private final AgentTaskPersistenceService taskPersistenceService;
    private final ConversationTaskLockService conversationTaskLockService;
    private final TaskCancellationService taskCancellationService;
    private final TaskEventService taskEventService;
    private final AgentTaskRunner agentTaskRunner;
    private final ConcurrentMap<String, Disposable> localTaskExecutions = new ConcurrentHashMap<>();

    /**
     * 功能：创建排障任务，并返回客户端可以持续读取的任务事件流。
     * 输入：当前用户、会话编号、用户问题和幂等键。
     * 输出：已有任务返回历史事件；新任务返回实时事件；参数或权限错误返回异常。
     *
     * 执行步骤：1、按幂等键查找已有任务；2、已有任务直接恢复事件；
     * 3、没有已有任务时申请会话锁并创建任务；4、返回任务事件流。
     * 注意：本方法只负责任务生命周期和事件流，不负责构建 messages 或运行 Agent 循环。
     * 为什么单独保留这一层：Controller 只负责接收请求，任务生命周期规则集中在这里，
     * SSE 连接断开也不会影响后台任务继续执行。
     */
    public Flux<TaskStreamEvent> startTask(UserRequestContext userContext, String conversationId,
        CreateTaskRequest request, String idempotencyKey) {
        // 起点：先查幂等任务；终点：返回历史事件或新任务的实时事件流。
        Mono<Optional<AgentTaskEntity>> existingTask = taskQueryService
            .findExistingTask(userContext, conversationId, idempotencyKey);
        return existingTask.flatMapMany(task -> resumeExistingTaskOrCreateNewTask(
            task, userContext, conversationId, request, idempotencyKey));
    }

    /**
     * 功能：根据任务编号恢复事件流，支持客户端断线后继续接收进度。
     * 输入：当前用户、任务编号和客户端最后收到的事件编号。
     * 输出：从指定事件之后开始的历史事件、实时事件或最终结果事件。
     * 执行步骤：1、校验任务归属；2、检查任务事件状态；3、选择唯一事件来源并返回。
     */
    public Flux<TaskStreamEvent> resumeTaskEvents(UserRequestContext userContext, String taskId,
        String lastEventId) {
        // 起点：按权限查任务；换源：把任务换成历史事件、实时事件或最终结果事件。
        Mono<AgentTaskEntity> ownedTask = taskQueryService.getOwnedTask(userContext, taskId);
        return ownedTask.flatMapMany(task -> resumeKnownTaskEvents(task, lastEventId));
    }

    /**
     * 功能：记录并广播任务取消请求，使当前执行实例尽快停止模型和工具调用。
     * 输入：当前用户和任务编号。
     * 输出：取消请求写入数据库并发送成功后完成；任务不存在或已结束时返回异常。
     * 执行步骤：1、校验任务归属并记录取消状态；2、通知正在执行的实例；
     * 3、由执行实例生成终止事件。
     */
    public Mono<Void> cancelTask(UserRequestContext userContext, String taskId) {
        return taskPersistenceService.requestCancellation(userContext, taskId)
            .then(taskCancellationService.sendCancellation(taskId));
    }

    /**
     * 功能：获取会话级互斥锁并创建新任务。
     * 输入：用户、会话、问题、幂等键和新生成的锁令牌。
     * 输出：新任务的实时事件流；会话已有任务时返回冲突；创建异常时恢复原异常。
     * 执行步骤：1、申请会话锁；2、锁成功后创建任务；
     * 3、创建失败时释放锁并返回原异常。
     */
    private Flux<TaskStreamEvent> createNewTaskWithConversationLock(UserRequestContext userContext,
        String conversationId,
        CreateTaskRequest request, String idempotencyKey) {
        String lockToken = UUID.randomUUID().toString();
        // 起点：申请会话锁；换源：锁成功后创建任务；出口：任务事件流。
        Mono<Boolean> lockResult = conversationTaskLockService
            .tryLockConversation(userContext, conversationId, lockToken);
        return lockResult.flatMapMany(locked -> createTaskAndOpenEventStream(
            locked, userContext, conversationId, request, idempotencyKey, lockToken));
    }

    /**
     * 功能：在已经获取会话锁的前提下创建任务并打开任务事件流。
     * 输入：锁结果、用户请求、幂等键和锁令牌。
     * 输出：复用任务的历史事件流，或新任务的实时事件流。
     * 执行步骤：1、锁失败时返回会话冲突；2、锁成功时写入任务；
     * 3、根据创建结果选择恢复或启动后台执行。
     */
    private Flux<TaskStreamEvent> createTaskAndOpenEventStream(boolean locked, UserRequestContext userContext,
        String conversationId, CreateTaskRequest request, String idempotencyKey, String lockToken) {
        if (!locked) {
            return Flux.error(AgentException.conflict("该会话已有正在执行的任务"));
        }
        Mono<TaskStartResult> taskStartResult = taskPersistenceService
            .createTask(userContext, conversationId, request, idempotencyKey)
            .onErrorResume(exception -> releaseLockAfterTaskCreateFailure(
                userContext, conversationId, lockToken, exception));
        return taskStartResult.flatMapMany(result -> openEventStreamAfterTaskCreation(
            userContext, result, lockToken));
    }

    /** 释放任务创建阶段占用的会话锁，并保留创建任务时的原始异常。 */
    private Mono<TaskStartResult> releaseLockAfterTaskCreateFailure(UserRequestContext userContext,
        String conversationId, String lockToken, Throwable exception) {
        return conversationTaskLockService.releaseTaskLock(userContext, conversationId, lockToken)
            .then(Mono.error(exception));
    }

    /**
     * 功能：在“复用已有任务”和“创建新任务”之间做一次明确分流。
     * 输入：幂等查询结果和新任务所需的请求信息。
     * 输出：已有任务从事件起点恢复；没有已有任务则进入新任务创建流程。
     * 执行步骤：1、判断查询结果；2、有结果时恢复事件；3、无结果时申请会话锁。
     */
    private Flux<TaskStreamEvent> resumeExistingTaskOrCreateNewTask(Optional<AgentTaskEntity> existingTask,
        UserRequestContext userContext, String conversationId, CreateTaskRequest request,
        String idempotencyKey) {
        return existingTask.isPresent()
            ? resumeKnownTaskEvents(existingTask.get(), "0-0")
            : createNewTaskWithConversationLock(userContext, conversationId, request, idempotencyKey);
    }

    /**
     * 功能：任务创建完成后选择事件流，并在新任务路径启动后台执行。
     * 输入：任务创建结果和会话锁令牌。
     * 输出：复用任务的历史事件，或新任务的实时事件流。
     * 执行步骤：1、复用旧任务时释放本次锁；2、新任务先建立实时订阅；
     * 3、订阅建立后启动后台执行。
     * 为什么先订阅再启动：避免后台先写入首个事件，导致客户端建立连接时
     * 错过任务开始事件。
     */
    private Flux<TaskStreamEvent> openEventStreamAfterTaskCreation(UserRequestContext userContext,
        TaskStartResult taskStartResult, String lockToken) {
        if (taskStartResult.existingTask()) {
            return conversationTaskLockService.releaseTaskLock(userContext,
                    taskStartResult.task().getConversationId(), lockToken)
                .thenMany(resumeKnownTaskEvents(taskStartResult.task(), "0-0"));
        }
        return taskEventService.liveEvents(taskStartResult.task().getId())
            // 先完成 SSE 订阅，再启动后台执行，避免任务首个事件早于连接建立而丢失。
            .doOnSubscribe(ignored -> startTaskExecution(userContext, taskStartResult, lockToken))
            .takeUntil(this::isTaskFinished);
    }

    /**
     * 功能：启动任务执行链但不等待执行结果，并保存本机取消引用。
     * 输入：用户上下文、任务创建结果和会话锁令牌。
     * 输出：无；任务执行异常会记录日志，任务终态由任务主链负责保存。
     * 执行步骤：1、创建任务执行链；2、在允许订阅的边界启动；
     * 3、保存可取消引用；4、结束时清理引用。
     * 为什么不等待：SSE 只负责传递事件，任务执行必须与客户端连接解耦，
     * 客户端断开后任务仍需继续收敛。
     */
    private void startTaskExecution(UserRequestContext userContext,
        TaskStartResult taskStartResult, String lockToken) {
        String taskId = taskStartResult.task().getId();
        Disposable taskExecution = agentTaskRunner.runTask(userContext, taskStartResult, lockToken)
            .doFinally(signal -> localTaskExecutions.remove(taskId))
            .subscribe(null, exception -> log.error("任务执行失败，taskId={}", taskId, exception));
        localTaskExecutions.put(taskId, taskExecution);
    }

    /**
     * 根据任务状态选择历史、实时或最终事件，保证断线重连后仍能获取任务进度。
     *
     * 续传步骤：1、缓存有事件时继续读取；2、缓存清理后根据 MySQL 生成结束事件。
     * @param task
     * @param lastEventId
     * @return
     */
    private Flux<TaskStreamEvent> resumeKnownTaskEvents(AgentTaskEntity task, String lastEventId) {
        Mono<Boolean> hasSavedEvents = taskEventService.hasSavedEvents(task.getId());
        // 起点：检查 Redis 是否有事件；换源：实时通道、历史续传或
        // 数据库最终结果三选一。
        return hasSavedEvents.flatMapMany(hasEvents -> chooseTaskEventSource(
            task, lastEventId, hasEvents));
    }

    /** 按事件保存状态选择唯一事件来源，避免同一个 SSE 连接重复读取多条管道。 */
    private Flux<TaskStreamEvent> chooseTaskEventSource(AgentTaskEntity task,
        String lastEventId, boolean hasSavedEvents) {
        if (taskEventService.hasLiveEvents(task.getId())) {
            return taskEventService.liveEvents(task.getId()).takeUntil(this::isTaskFinished);
        }
        if (hasSavedEvents || TaskStatus.RUNNING.name().equals(task.getStatus())) {
            return taskEventService.resumeEvents(task.getId(), lastEventId)
                .takeUntil(this::isTaskFinished);
        }
        return createFinishedTaskEvent(task).flux();
    }

    /** 在任务事件缓存已清理时，根据数据库中的最终助手消息重建结束事件。 */
    private Mono<TaskStreamEvent> createFinishedTaskEvent(AgentTaskEntity task) {
        return conversationQueryService.findMessage(task.getConversationId(), task.getAssistantMessageId())
            .map(optional -> {
            String answer = optional.map(ConversationMessageEntity::getContent).orElse("");
            AgentTaskEvent event = TaskStatus.COMPLETED.name().equals(task.getStatus())
                ? AgentTaskEvent.taskCompleted(task.getId(), answer, task.getModelRequestCount(), List.of(),
                    taskElapsedMillis(task), resolveTaskOutcome(task), null)
                : AgentTaskEvent.taskFailed(task.getId(), Optional.ofNullable(task.getErrorCode())
                    .orElse("TASK_FAILED"), Optional.ofNullable(task.getErrorMessage()).orElse("任务未完成"),
                    taskElapsedMillis(task));
            return new TaskStreamEvent("database-result", event);
        });
    }

    /** 读取已持久化任务结果，并兼容改造前完成任务没有 outcome 的历史数据。 */
    private TaskOutcome resolveTaskOutcome(AgentTaskEntity task) {
        if (task.getOutcome() == null || task.getOutcome().isBlank()) {
            return TaskOutcome.CONTINUE;
        }
        try {
            return TaskOutcome.valueOf(task.getOutcome());
        } catch (IllegalArgumentException exception) {
            log.warn("任务结果无法识别，按 CONTINUE 恢复事件，taskId={}，outcome={}",
                task.getId(), task.getOutcome());
            return TaskOutcome.CONTINUE;
        }
    }

    /** 计算历史任务的服务端耗时，供事件缓存清理后的恢复场景继续展示真实耗时。 */
    private Long taskElapsedMillis(AgentTaskEntity task) {
        if (task.getStartedAt() == null || task.getCompletedAt() == null) {
            return null;
        }
        return Duration.between(task.getStartedAt(), task.getCompletedAt()).toMillis();
    }

    /** 判断事件流是否已经到达任务终态，用于关闭当前 SSE 连接。 */
    private boolean isTaskFinished(TaskStreamEvent event) {
        return isTaskFinished(event.event());
    }

    /** 判断 Agent 事件是否表示任务已经完成或失败，其他事件继续保持流式传递。 */
    private boolean isTaskFinished(AgentTaskEvent event) {
        return event.getType() == AgentTaskEventType.TASK_COMPLETED
            || event.getType() == AgentTaskEventType.TASK_FAILED;
    }

    /** 服务停机时取消本机任务订阅，未完成任务交由后续心跳恢复机制处理。 */
    @PreDestroy
    public void stopLocalTasks() {
        localTaskExecutions.values().forEach(Disposable::dispose);
        localTaskExecutions.clear();
    }

}
