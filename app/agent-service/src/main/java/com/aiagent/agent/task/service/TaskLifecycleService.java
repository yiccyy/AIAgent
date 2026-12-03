package com.aiagent.agent.task.service;

import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.conversation.entity.ConversationMessageEntity;
import com.aiagent.agent.conversation.service.ConversationQueryService;
import com.aiagent.agent.conversation.service.ConversationTitleService;
import com.aiagent.agent.task.api.CreateTaskRequest;
import com.aiagent.agent.task.api.TaskTimelineResponse;
import com.aiagent.agent.task.api.TaskStatusResponse;
import com.aiagent.agent.config.task.AgentExecutionScheduler;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.enums.TaskOutcome;
import com.aiagent.agent.task.enums.TaskStatus;
import com.aiagent.agent.observability.HarnessLog;
import com.aiagent.agent.observability.TaskFirstTokenMetrics;
import com.aiagent.agent.task.event.AgentTaskEvent;
import com.aiagent.agent.task.event.AgentTaskEventType;
import com.aiagent.agent.task.event.TaskEventService;
import com.aiagent.agent.task.event.TaskEventDeliveryScheduler;
import com.aiagent.agent.task.event.TaskStreamEvent;
import com.aiagent.agent.task.model.TaskStartResult;
import com.aiagent.agent.task.model.TaskResult;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.Disposable;
import reactor.core.Disposables;
import reactor.util.retry.Retry;

/**
 * 负责排障任务的创建、事件流管理、断线续传和跨实例取消。
 *
 * <p>本类不负责构建模型上下文，也不负责运行 Agent 循环；任务执行统一交给
 * {@link AgentTaskRunner}，便于从任务执行入口直接阅读核心流程。</p>
 *
 * <p>新任务导航：AgentTaskController.submitTask -> submitTask ->
 * AgentTaskRunner.runTask -> AgentLoopService.runMainLoop。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TaskLifecycleService {

    private final ConversationQueryService conversationQueryService;
    private final AgentTaskQueryService taskQueryService;
    private final AgentTaskPersistenceService taskPersistenceService;
    private final TaskEventService taskEventService;
    private final TaskEventDeliveryScheduler deliveryScheduler;
    private final AgentTaskRunner agentTaskRunner;
    private final AgentExecutionScheduler agentExecutionScheduler;
    private final TaskExecutionRegistry taskExecutionRegistry;
    private final TaskFirstTokenMetrics taskFirstTokenMetrics;
    private final ConversationTitleService conversationTitleService;

    /**
     * 以幂等键创建后台任务并返回标识，事件连接由客户端另行建立。
     * 执行步骤：1、事务内锁定会话并核对幂等请求；2、创建任务或复用同一请求；
     * 3、异步生成语义标题；4、为新任务提交执行线程。
     */
    public String submitTask(UserRequestContext userContext, String conversationId,
        CreateTaskRequest request, String idempotencyKey) {
        long requestStartedNanos = System.nanoTime();
        TaskStartResult result = taskPersistenceService.createTask(
            userContext, conversationId, request, idempotencyKey);
        if (result.existingTask()) {
            return result.task().getId();
        }
        taskFirstTokenMetrics.startTask(result.task().getId(), result.mode(), requestStartedNanos);
        conversationTitleService.startTitleGeneration(userContext, result, request.content());
        try {
            startTaskExecution(userContext, result);
        } catch (Throwable exception) {
            handleTaskExecutionStartFailure(result, exception);
        }
        return result.task().getId();
    }

    /** 1、校验任务归属；2、按事件游标订阅；3、把可释放订阅交给 HTTP 连接管理。 */
    public Disposable resumeTaskEvents(UserRequestContext userContext, String taskId, String lastEventId,
        Consumer<TaskStreamEvent> eventConsumer, Consumer<Throwable> errorConsumer) {
        try {
            AgentTaskEntity task = taskQueryService.getOwnedTask(userContext, taskId);
            return resumeKnownTaskEventsReactive(task, lastEventId == null ? "0-0" : lastEventId)
                // 只在写入 HTTP 响应前切换线程，Redis 与数据库读取仍使用各自的线程池。
                .publishOn(deliveryScheduler.scheduler(), 1)
                .subscribe(eventConsumer, errorConsumer);
        } catch (Throwable exception) {
            errorConsumer.accept(exception);
            return Disposables.disposed();
        }
    }

    /** 把任务提交到 Agent 专用线程池，客户端断开不会取消任务本身。 */
    private void startTaskExecution(UserRequestContext userContext, TaskStartResult taskStartResult) {
        String taskId = taskStartResult.task().getId();
        AtomicBoolean startFailed = new AtomicBoolean();
        Future<?> execution = agentExecutionScheduler.submit(
            () -> runTaskOnExecutionThread(userContext, taskStartResult, taskId),
            exception -> {
                startFailed.set(true);
                handleTaskExecutionStartFailure(taskStartResult, exception);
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
        String taskId) {
        try {
            agentTaskRunner.runTask(userContext, taskStartResult);
        } catch (Throwable exception) {
            log.error("任务执行线程发生未处理异常，taskId={}", taskId, exception);
        } finally {
            taskExecutionRegistry.remove(taskId);
        }
    }

    /** 线程池未能开始任务时保存失败终态，避免任务永久停在 RUNNING。 */
    private void handleTaskExecutionStartFailure(TaskStartResult taskStartResult, Throwable exception) {
        taskExecutionRegistry.remove(taskStartResult.task().getId());
        log.warn("任务未能进入执行线程，taskId={}", taskStartResult.task().getId(), exception);
        HarnessLog.event("TASK_START_REJECTED", taskStartResult.task().getId())
            .field("exceptionType", exception.getClass().getSimpleName()).warn();
        AgentTaskEvent failed = AgentTaskEvent.taskFailed(taskStartResult.task().getId(),
            "TASK_EXECUTION_REJECTED", "任务执行资源暂时繁忙，请稍后重试", null);
        try {
            taskPersistenceService.finishTask(taskStartResult,
                new TaskResult(TaskStatus.FAILED.name(),
                    failed.getErrorMessage() + "，未生成完整回答，请稍后重试。", 0,
                    failed.getErrorCode(), failed.getErrorMessage(),
                    List.of()));
            taskEventService.appendTerminalEvent(taskStartResult.task().getId(), failed);
        } catch (Throwable persistException) {
            log.error("任务启动失败结果保存异常，taskId={}",
                taskStartResult.task().getId(), persistException);
            HarnessLog.event("TASK_RESULT_SAVE_FAILED", taskStartResult.task().getId())
                .field("exceptionType", persistException.getClass().getSimpleName()).error();
        } finally {
            taskFirstTokenMetrics.generationFinished(taskStartResult.task().getId(), failed);
            taskExecutionRegistry.remove(taskStartResult.task().getId());
        }
    }

    /** 取消入口：持久化取消请求，执行实例在安全边界按数据库状态停止。 */
    public void cancelTask(UserRequestContext userContext, String taskId) {
        taskPersistenceService.requestCancellation(userContext, taskId);
    }

    /** 时间线查询入口，返回普通对象。 */
    public TaskTimelineResponse getTaskTimeline(UserRequestContext userContext, String taskId) {
        return taskQueryService.getOwnedTaskTimeline(userContext, taskId);
    }

    /** 只读取任务主表状态，供前端低频核对终态，避免反复构建完整时间线。 */
    public TaskStatusResponse getTaskStatus(UserRequestContext userContext, String taskId) {
        AgentTaskEntity task = taskQueryService.getOwnedTask(userContext, taskId);
        return new TaskStatusResponse(task.getId(), task.getStatus());
    }

    /**
     * 根据任务状态选择事件来源。
     * 续传步骤：1、已结束任务读取数据库结果；2、运行中按游标读取 Redis；
     * 3、定期核对数据库终态，确保 Redis 故障或终态事件延迟时连接仍能收敛。
     */
    private Flux<TaskStreamEvent> resumeKnownTaskEventsReactive(AgentTaskEntity task, String lastEventId) {
        if (!TaskStatus.RUNNING.name().equals(task.getStatus())) {
            return createFinishedTaskEventReactive(task).flux();
        }
        Flux<TaskStreamEvent> redisEvents = taskEventService.resumeEventsReactive(task.getId(), lastEventId)
            .retryWhen(Retry.backoff(Long.MAX_VALUE, Duration.ofSeconds(1))
                .maxBackoff(Duration.ofSeconds(30))
                .doBeforeRetry(signal -> log.warn("任务事件读取失败，等待重试，taskId={}", task.getId(),
                    signal.failure())));
        Flux<TaskStreamEvent> databaseResult = Flux.interval(Duration.ZERO, Duration.ofSeconds(5))
            .concatMap(ignored -> taskQueryService.getOwnedTaskReactive(
                new UserRequestContext(task.getTenantId(), task.getUserId()), task.getId()))
            .filter(current -> !TaskStatus.RUNNING.name().equals(current.getStatus()))
            .concatMap(current -> createFinishedTaskEventReactive(current));
        // Redis 是投递副本；终态以数据库为准，合并后只发出首个终态事件。
        return Flux.merge(redisEvents, databaseResult).takeUntil(this::isTaskFinished);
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

    /** 读取已持久化任务结果。
     * 数据库迁移未完成时拒绝恢复，避免把未知结果误判为继续排查。 */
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
