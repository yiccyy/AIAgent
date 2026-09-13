package com.aiagent.agent.task.service;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.conversation.entity.ConversationMessageEntity;
import com.aiagent.agent.conversation.service.ConversationQueryService;
import com.aiagent.agent.task.api.CreateTaskRequest;
import com.aiagent.agent.task.api.TaskTimelineResponse;
import com.aiagent.agent.config.task.AgentExecutionScheduler;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.enums.TaskOutcome;
import com.aiagent.agent.task.enums.TaskStatus;
import com.aiagent.agent.observability.HarnessLog;
import com.aiagent.agent.task.event.AgentTaskEvent;
import com.aiagent.agent.task.event.AgentTaskEventType;
import com.aiagent.agent.task.event.TaskEventService;
import com.aiagent.agent.task.event.TaskStreamEvent;
import com.aiagent.agent.task.event.TaskEventLivePublisher.TaskEventSubscription;
import com.aiagent.agent.task.model.TaskStartResult;
import com.aiagent.agent.task.model.TaskResult;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 负责排障任务的创建、事件流管理、断线续传和跨实例取消。
 *
 * <p>本类不负责构建模型上下文，也不负责运行 Agent 循环；任务执行统一交给
 * {@link AgentTaskRunner}，便于从任务执行入口直接阅读核心流程。</p>
 *
 * <p>新任务导航：AgentTaskController.startTask -> startTask -> createNewTask ->
 * AgentTaskRunner.runTask -> AgentLoopService.runMainLoop。</p>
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
    private final AgentExecutionScheduler agentExecutionScheduler;
    private final TaskExecutionRegistry taskExecutionRegistry;

    /**
     * 任务入口：完成任务创建，提交实际执行，并把事件交给事件监听器。
     *
     * <p>执行步骤：1、按幂等键查询；2、申请会话锁并创建任务；
     * 3、先订阅事件再提交主循环；4、事件终态后关闭事件监听。</p>
     */
    public TaskEventSubscription startTask(UserRequestContext userContext, String conversationId,
        CreateTaskRequest request, String idempotencyKey, Consumer<TaskStreamEvent> eventConsumer,
        Consumer<Throwable> errorConsumer) {
        try {
            Optional<AgentTaskEntity> existingTask = taskQueryService.findExistingTask(userContext, conversationId, idempotencyKey);
            if (existingTask.isPresent()) {
                subscribeToTaskEvents(existingTask.get(), "0-0", eventConsumer, errorConsumer);
                return null;
            }
            return createNewTask(userContext, conversationId, request, idempotencyKey, eventConsumer, errorConsumer);
        } catch (Throwable exception) {
            errorConsumer.accept(exception);
            return null;
        }
    }

    /** 断线续传入口：校验任务归属后把历史和实时事件交给事件监听器。 */
    public void resumeTaskEvents(UserRequestContext userContext, String taskId, String lastEventId,
        Consumer<TaskStreamEvent> eventConsumer, Consumer<Throwable> errorConsumer) {
        try {
            AgentTaskEntity task = taskQueryService.getOwnedTask(userContext, taskId);
            resumeKnownTaskEventsReactive(task, lastEventId == null ? "0-0" : lastEventId)
                .subscribe(eventConsumer, errorConsumer);
        } catch (Throwable exception) {
            errorConsumer.accept(exception);
        }
    }

    /** 任务创建路径：锁成功后写入任务，并确保事件订阅先于主循环启动。 */
    private TaskEventSubscription createNewTask(UserRequestContext userContext, String conversationId,
        CreateTaskRequest request, String idempotencyKey, Consumer<TaskStreamEvent> eventConsumer,
        Consumer<Throwable> errorConsumer) {
        String lockToken = UUID.randomUUID().toString();
        boolean locked = conversationTaskLockService.tryLockConversation(userContext, conversationId, lockToken);
        if (!locked) {
            throw AgentException.conflict("该会话已有正在执行的任务");
        }
        TaskStartResult taskStartResult;
        try {
            taskStartResult = taskPersistenceService.createTask(userContext, conversationId, request, idempotencyKey);
        } catch (Throwable exception) {
            conversationTaskLockService.releaseTaskLock(userContext, conversationId, lockToken);
            throw exception;
        }
        return subscribeToNewTask(taskStartResult, userContext, lockToken, eventConsumer, errorConsumer);
    }

    /** 新任务先注册事件订阅，再提交任务执行线程，避免首个任务事件丢失。 */
    private TaskEventSubscription subscribeToNewTask(TaskStartResult taskStartResult,
        UserRequestContext userContext,
        String lockToken, Consumer<TaskStreamEvent> eventConsumer, Consumer<Throwable> errorConsumer) {
        TaskEventSubscription subscription = taskEventService.subscribeLiveEvents(taskStartResult.task().getId(), eventConsumer);
        try {
            startTaskExecution(userContext, taskStartResult, lockToken, subscription, errorConsumer);
            return subscription;
        } catch (Throwable exception) {
            handleTaskExecutionStartFailure(taskStartResult, userContext, lockToken, subscription, exception, errorConsumer);
            throw exception;
        }
    }

    /** 已存在任务直接接入历史或实时事件，不重复创建任务和用户消息。 */
    private void subscribeToTaskEvents(AgentTaskEntity task, String lastEventId,
        Consumer<TaskStreamEvent> eventConsumer, Consumer<Throwable> errorConsumer) {
        resumeKnownTaskEventsReactive(task, lastEventId).subscribe(eventConsumer, errorConsumer);
    }

    /** 把任务提交到 Agent 专用线程池，客户端断开不会取消任务本身。 */
    private void startTaskExecution(UserRequestContext userContext, TaskStartResult taskStartResult,
        String lockToken, TaskEventSubscription subscription, Consumer<Throwable> errorConsumer) {
        String taskId = taskStartResult.task().getId();
        AtomicBoolean startFailed = new AtomicBoolean();
        Future<?> execution = agentExecutionScheduler.submit(
            () -> runTaskOnExecutionThread(userContext, taskStartResult, lockToken, taskId),
            exception -> {
                startFailed.set(true);
                handleTaskExecutionStartFailure(taskStartResult, userContext, lockToken,
                    subscription, exception, errorConsumer);
            });
        taskExecutionRegistry.register(taskId, execution);
        if (startFailed.get() || execution.isDone()) {
            taskExecutionRegistry.remove(taskId, execution);
        }
    }

    /**
     * 在线程池执行任务，负责记录异常并清理引用；任务内部负责业务失败收敛。
     *
     * <p>为什么在这里统一清理：保证正常和异常退出都会移除本地执行引用，
     * 避免取消和停机逻辑继续操作已结束任务。</p>
     */
    private void runTaskOnExecutionThread(UserRequestContext userContext, TaskStartResult taskStartResult,
        String lockToken, String taskId) {
        try {
            agentTaskRunner.runTask(userContext, taskStartResult, lockToken);
        } catch (Throwable exception) {
            log.error("任务执行线程发生未处理异常，taskId={}", taskId, exception);
        } finally {
            taskExecutionRegistry.remove(taskId);
        }
    }

    /** 线程池未能开始任务时保存失败终态并释放锁，避免任务永久停在 RUNNING。 */
    private void handleTaskExecutionStartFailure(TaskStartResult taskStartResult,
        UserRequestContext userContext, String lockToken, TaskEventSubscription subscription,
        Throwable exception, Consumer<Throwable> errorConsumer) {
        taskExecutionRegistry.remove(taskStartResult.task().getId());
        log.warn("任务未能进入执行线程，taskId={}", taskStartResult.task().getId(), exception);
        HarnessLog.event("TASK_START_REJECTED", taskStartResult.task().getId())
            .field("exceptionType", exception.getClass().getSimpleName()).warn();
        try {
            AgentTaskEvent failed = AgentTaskEvent.taskFailed(taskStartResult.task().getId(),
                "TASK_EXECUTION_REJECTED", "任务执行资源暂时繁忙，请稍后重试", null);
            taskPersistenceService.finishTask(taskStartResult,
                new TaskResult(TaskStatus.FAILED.name(), "", 0, failed.getErrorCode(), failed.getErrorMessage(),
                    List.of()));
            taskEventService.appendTerminalEvent(taskStartResult.task().getId(), failed);
            subscription.close();
        } catch (Throwable persistException) {
            subscription.close();
            log.error("任务启动失败结果保存异常，taskId={}",
                taskStartResult.task().getId(), persistException);
            HarnessLog.event("TASK_RESULT_SAVE_FAILED", taskStartResult.task().getId())
                .field("exceptionType", persistException.getClass().getSimpleName()).error();
            errorConsumer.accept(persistException);
        } finally {
            try {
                conversationTaskLockService.releaseTaskLock(userContext,
                    taskStartResult.task().getConversationId(), lockToken);
            } catch (RuntimeException releaseException) {
                log.error("任务启动失败后释放会话锁异常，taskId={}",
                    taskStartResult.task().getId(), releaseException);
            }
            taskExecutionRegistry.remove(taskStartResult.task().getId());
        }
    }

    /** 取消入口：先写数据库，再发送跨实例通知。 */
    public void cancelTask(UserRequestContext userContext, String taskId) {
        taskPersistenceService.requestCancellation(userContext, taskId);
        taskCancellationService.sendCancellation(taskId);
    }

    /** 时间线查询入口，返回普通对象。 */
    public TaskTimelineResponse getTaskTimeline(UserRequestContext userContext, String taskId) {
        return taskQueryService.getOwnedTaskTimeline(userContext, taskId);
    }

    /**
     * 根据任务状态选择历史、实时或最终事件，保证断线重连后仍能获取任务进度。
     *
     * 续传步骤：1、缓存有事件时继续读取；2、缓存清理后根据 MySQL 生成结束事件。
     * @param task
     * @param lastEventId
     * @return
     */
    private Flux<TaskStreamEvent> resumeKnownTaskEventsReactive(AgentTaskEntity task, String lastEventId) {
        Mono<Boolean> hasSavedEvents = taskEventService.hasSavedEventsReactive(task.getId());
        // 起点：检查 Redis 是否有事件；换源：实时通道、历史续传或
        // 数据库最终结果三选一。
        return hasSavedEvents.flatMapMany(hasEvents -> chooseTaskEventSourceReactive(task, lastEventId, hasEvents));
    }

    /** 按事件保存状态选择唯一事件来源，避免同一个 SSE 连接重复读取多条管道。 */
    private Flux<TaskStreamEvent> chooseTaskEventSourceReactive(AgentTaskEntity task,
        String lastEventId, boolean hasSavedEvents) {
        // 已结束任务直接重建终态事件，避免历史事件缺少终态时恢复流永久轮询。
        if (!TaskStatus.RUNNING.name().equals(task.getStatus())) {
            return createFinishedTaskEventReactive(task).flux();
        }
        if (taskEventService.hasLiveEvents(task.getId())) {
            return taskEventService.liveEventsReactive(task.getId()).takeUntil(this::isTaskFinished);
        }
        if (hasSavedEvents || TaskStatus.RUNNING.name().equals(task.getStatus())) {
            return taskEventService.resumeEventsReactive(task.getId(), lastEventId).takeUntil(this::isTaskFinished);
        }
        return createFinishedTaskEventReactive(task).flux();
    }

    /** 在任务事件缓存已清理时，根据数据库中的最终助手消息重建结束事件。 */
    private Mono<TaskStreamEvent> createFinishedTaskEventReactive(AgentTaskEntity task) {
        return conversationQueryService.findMessageReactive(task.getConversationId(),
            task.getAssistantMessageId()).map(optional -> {
            String answer = optional.map(ConversationMessageEntity::getContent).orElse("");
            AgentTaskEvent event = TaskStatus.COMPLETED.name().equals(task.getStatus())
                ? AgentTaskEvent.taskCompleted(task.getId(), answer, task.getModelRequestCount(), List.of(),
                    taskElapsedMillis(task), resolveTaskOutcome(task), null)
                : AgentTaskEvent.taskFailed(task.getId(), Optional.ofNullable(task.getErrorCode())
                    .orElse("TASK_FAILED"), Optional.ofNullable(task.getErrorMessage()).orElse("任务未完成"),
                    answer, taskElapsedMillis(task));
            return new TaskStreamEvent("database-result", event);
        });
    }

    /** 读取已持久化任务结果；数据库迁移未完成时拒绝恢复，避免把未知结果误判为继续排查。 */
    private TaskOutcome resolveTaskOutcome(AgentTaskEntity task) {
        if (task.getOutcome() == null || task.getOutcome().isBlank()) {
            return TaskOutcome.CONTINUE;
        }
        try {
            return TaskOutcome.valueOf(task.getOutcome());
        } catch (IllegalArgumentException exception) {
            // 不把未知值降级为 CONTINUE，否则漏执行迁移时会向用户展示错误的任务状态。
            log.error("任务结果无法识别，拒绝恢复任务，taskId={}，outcome={}",
                task.getId(), task.getOutcome(), exception);
            throw new IllegalStateException("任务结果数据未完成迁移，无法恢复任务", exception);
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
        taskExecutionRegistry.cancelAll();
    }

}
