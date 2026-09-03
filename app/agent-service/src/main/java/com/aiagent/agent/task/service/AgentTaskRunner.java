package com.aiagent.agent.task.service;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.properties.AppProperties.AgentTaskProperties;
import com.aiagent.agent.context.AgentExecutionContextBuilder;
import com.aiagent.agent.conversation.cache.ConversationCacheMessage;
import com.aiagent.agent.conversation.entity.ConversationMessageEntity;
import com.aiagent.agent.conversation.entity.ConversationSummaryEntity;
import com.aiagent.agent.conversation.enums.MessageStatus;
import com.aiagent.agent.conversation.service.ConversationCacheService;
import com.aiagent.agent.conversation.service.ConversationQueryService;
import com.aiagent.agent.conversation.service.ConversationSummaryService;
import com.aiagent.agent.core.AgentLoopService;
import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.enums.TaskStatus;
import com.aiagent.agent.task.event.AgentTaskEvent;
import com.aiagent.agent.task.event.AgentTaskEventType;
import com.aiagent.agent.task.event.TaskEventService;
import com.aiagent.agent.task.event.TaskStreamEvent;
import com.aiagent.agent.task.model.TaskResult;
import com.aiagent.agent.task.model.TaskStartResult;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.service.ToolResultFormatter;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 执行已经创建好的排障任务。
 *
 * <p>这是真正的任务执行主线：1、取得任务执行权；2、构建 Agent 上下文；
 * 3、运行模型与工具循环；4、保存并发布事件；5、保存任务结果和会话缓存。</p>
 *
 * <p>阅读导航：先看 {@link #buildContextAndRunAgentLoop}，再跳到
 * {@code AgentLoopService.executeLoop}，那里是消息、模型和工具的最小闭环。</p>
 *
 * <p>任务创建和 SSE 连接由 {@link TaskLifecycleService} 负责，本类只负责一次任务的后台执行，
 * 这样从执行入口可以直接找到上下文、Agent 循环和结果收敛代码。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentTaskRunner {

    private static final int PARTIAL_ANSWER_SAVE_INTERVAL = 512;
    private static final String EXECUTOR_ID = UUID.randomUUID().toString();

    private final ConversationQueryService conversationQueryService;
    private final AgentTaskQueryService taskQueryService;
    private final AgentTaskPersistenceService taskPersistenceService;
    private final AgentExecutionContextBuilder contextBuilder;
    private final ConversationTaskLockService conversationTaskLockService;
    private final TaskCancellationService taskCancellationService;
    private final TaskEventService taskEventService;
    private final ConversationCacheService conversationCacheService;
    private final ConversationSummaryService summaryService;
    private final AgentTaskProperties taskProperties;
    private final AgentLoopService agentLoopService;
    private final ToolResultFormatter toolResultFormatter;

    /**
     * 执行一次已创建的任务。
     *
     * <p>执行步骤：1、取得数据库执行权；2、构建 Agent 上下文；</p>
     * <p>3、运行 Agent 主循环并保存事件；</p>
     * <p>4、保存任务结果和会话缓存；5、释放会话锁。</p>
     */
    public Mono<Void> runTask(UserRequestContext userContext, TaskStartResult taskStartResult,
        String lockToken) {
        TaskExecutionState state = new TaskExecutionState();
        Mono<Void> executionPermission = tryGetTaskExecutionPermission(taskStartResult);
        final Mono<Void> runAgentLoop = buildContextAndRunAgentLoop(userContext, taskStartResult, lockToken, state);
        Mono<Void> execution = executionPermission.then(runAgentLoop)
            .onErrorResume(exception -> handleUnexpectedTaskFailure(
                userContext, taskStartResult, state, exception));
        return releaseTaskLockAfterExecution(execution, userContext, taskStartResult, lockToken);
    }

    /** 尝试取得任务执行权，防止多个实例同时调用模型并写入同一任务。 */
    private Mono<Void> tryGetTaskExecutionPermission(TaskStartResult taskStartResult) {
        Mono<Boolean> permissionResult = taskPersistenceService
            .tryGetTaskExecutionPermission(taskStartResult.task().getId(), EXECUTOR_ID);
        return permissionResult.flatMap(permissionGranted -> {
            if (!Boolean.TRUE.equals(permissionGranted)) {
                return Mono.error(AgentException.conflict("任务执行权已被其他实例占用"));
            }
            taskStartResult.task().setCurrentExecutorId(EXECUTOR_ID);
            return Mono.empty();
        });
    }

    /**
     * 先构建模型上下文，再把上下文交给 Agent 主循环。
     *
     * <p>执行步骤：1、从缓存或数据库读取会话内容；2、生成 messages 和执行上下文；
     * 3、运行 Agent；4、逐个保存并发布 Agent 事件。</p>
     */
    private Mono<Void> buildContextAndRunAgentLoop(UserRequestContext userContext, TaskStartResult taskStartResult,
        String lockToken, TaskExecutionState state) {
        Mono<AgentExecutionContext> context = contextBuilder.buildContext(userContext, taskStartResult);
        return context.flatMapMany(value ->
            runAgentLoopAndSaveEvents(userContext, taskStartResult, lockToken, value, state)).then();
    }

    /** 任务执行结束后释放会话锁；释放失败不覆盖已经产生的任务结果。 */
    private Mono<Void> releaseTaskLockAfterExecution(Mono<Void> execution,
        UserRequestContext userContext, TaskStartResult taskStartResult, String lockToken) {
        Mono<Void> releaseLock = conversationTaskLockService.releaseTaskLock(userContext,
            taskStartResult.task().getConversationId(), lockToken);
        return execution.then(releaseLock).onErrorResume(exception -> {
            log.error("释放会话任务锁失败，taskId={}", taskStartResult.task().getId(), exception);
            return Mono.empty();
        });
    }

    /** 运行 Agent 主循环，同时监听停止信号，并按顺序保存和发布事件。 */
    private Flux<TaskStreamEvent> runAgentLoopAndSaveEvents(UserRequestContext userContext,
        TaskStartResult taskStartResult, String lockToken, AgentExecutionContext context,
        TaskExecutionState state) {
        state.context = context;
        Mono<Void> stopSignal = waitForStopRequest(userContext, taskStartResult, lockToken, state);
        Flux<AgentTaskEvent> agentEvents = agentLoopService.startAgentLoop(context);
        Flux<AgentTaskEvent> stoppableEvents = agentEvents.takeUntilOther(stopSignal)
            .concatWith(Flux.defer(() -> buildStoppedEvent(taskStartResult, state)));
        return stoppableEvents.concatMap(event -> saveAndPublishEvent(
            userContext, taskStartResult, state, event));
    }

    /** 监控取消、数据库取消和心跳状态，任何停止信号都会结束 Agent 事件流。 */
    private Mono<Void> waitForStopRequest(UserRequestContext userContext,
        TaskStartResult taskStartResult, String lockToken, TaskExecutionState state) {
        Mono<Void> cancellation = taskCancellationService
            .waitForCancellation(taskStartResult.task().getId())
            .doOnSuccess(ignored -> state.stopReason.compareAndSet(null, StopReason.CANCELLED));
        Mono<Void> databaseCancellation = waitForDatabaseCancellation(taskStartResult, state);
        Mono<Void> heartbeatFailure = waitForHeartbeatFailure(userContext, taskStartResult,
            lockToken, state);
        return Mono.firstWithSignal(cancellation, databaseCancellation, heartbeatFailure);
    }

    /** 定时查库，命中“已请求取消”后结束数据库取消检查。 */
    private Mono<Void> waitForDatabaseCancellation(TaskStartResult taskStartResult,
        TaskExecutionState state) {
        Flux<Boolean> cancellationChecks = Flux.interval(Duration.ofMillis(250))
            .concatMap(ignored -> taskQueryService.isCancellationRequested(taskStartResult.task().getId()));
        return cancellationChecks.filter(Boolean.TRUE::equals).next().then()
            .doOnSuccess(ignored -> state.stopReason.compareAndSet(null, StopReason.CANCELLED));
    }

    /** 定时续租 Redis 锁和数据库执行权，防止失去执行权后继续写数据。 */
    private Mono<Void> waitForHeartbeatFailure(UserRequestContext userContext,
        TaskStartResult taskStartResult, String lockToken, TaskExecutionState state) {
        Flux<Boolean> heartbeatChecks = Flux.interval(taskProperties.getHeartbeatInterval())
            .concatMap(ignored -> refreshHeartbeat(userContext, taskStartResult, lockToken));
        return heartbeatChecks.filter(Boolean.FALSE::equals).next().then()
            .doOnSuccess(ignored -> state.stopReason.compareAndSet(null, StopReason.HEARTBEAT_FAILURE));
    }

    /** 同时续租 Redis 会话锁和数据库执行权，并合并为一个是否仍可执行的结果。 */
    private Mono<Boolean> refreshHeartbeat(UserRequestContext userContext,
        TaskStartResult taskStartResult, String lockToken) {
        Mono<Boolean> lockAlive = conversationTaskLockService.refreshTaskLock(userContext,
            taskStartResult.task().getConversationId(), lockToken);
        Mono<Boolean> executionAlive = taskPersistenceService.refreshTaskExecution(
            taskStartResult.task().getId(), EXECUTOR_ID, taskStartResult.task().getExecutionVersion());
        return Mono.zip(lockAlive, executionAlive).map(result -> result.getT1() && result.getT2());
    }

    /** 把取消或心跳失效转换为客户端可以识别的任务失败事件。 */
    private Flux<AgentTaskEvent> buildStoppedEvent(TaskStartResult taskStartResult,
        TaskExecutionState state) {
        if (state.finished.get() || state.stopReason.get() == null) {
            return Flux.empty();
        }
        String taskId = taskStartResult.task().getId();
        if (state.stopReason.get() == StopReason.CANCELLED) {
            return Flux.just(AgentTaskEvent.taskFailed(taskId, "TASK_CANCELLED", "任务已取消",
                taskElapsedMillis(taskStartResult.task())));
        }
        return Flux.just(AgentTaskEvent.taskFailed(taskId, "TASK_HEARTBEAT_TIMEOUT",
            "任务心跳更新失败，请重试", taskElapsedMillis(taskStartResult.task())));
    }

    /** 统一保存 Agent 事件和任务终态。 */
    private Mono<TaskStreamEvent> saveAndPublishEvent(UserRequestContext userContext,
        TaskStartResult taskStartResult, TaskExecutionState state, AgentTaskEvent event) {
        if (event.getType() == AgentTaskEventType.CONTENT_DELTA && event.getContent() != null) {
            state.content.append(event.getContent());
        }
        Mono<Void> partialAnswerSave = shouldSavePartialAnswer(state)
            ? savePartialAnswer(taskStartResult, state) : Mono.empty();
        if (!isTaskFinished(event)) {
            return saveRunningTaskEvent(partialAnswerSave, taskStartResult, state, event);
        }
        state.finished.set(true);
        TaskResult taskResult = buildTaskResult(state, event);
        return saveFinishedTaskEvent(userContext, taskStartResult, state, taskResult, partialAnswerSave);
    }

    /** 保存普通事件；部分回答保存完成后才写入当前事件。 */
    private Mono<TaskStreamEvent> saveRunningTaskEvent(Mono<Void> partialAnswerSave,
        TaskStartResult taskStartResult, TaskExecutionState state, AgentTaskEvent event) {
        Mono<TaskStreamEvent> saveEvent = taskEventService.appendEvent(taskStartResult.task().getId(),
            state.context.getExecutorId(), state.context.getExecutionVersion(), event);
        return partialAnswerSave.then(saveEvent);
    }

    /** 按任务结果、会话缓存、摘要维护的顺序完成任务收尾。 */
    private Mono<TaskStreamEvent> saveFinishedTaskEvent(UserRequestContext userContext,
        TaskStartResult taskStartResult, TaskExecutionState state, TaskResult taskResult,
        Mono<Void> partialAnswerSave) {
        Mono<Void> saveResult = partialAnswerSave.then(taskPersistenceService.finishTask(
            taskStartResult, taskResult)).doOnSuccess(ignored -> state.resultSaved.set(true));
        Mono<Void> saveCache = saveResult.then(updateConversationCache(
            userContext, taskStartResult, taskResult));
        return saveCache.doOnSuccess(ignored -> refreshSummaryInBackground(
                userContext, taskStartResult.task().getConversationId()))
            .then(Mono.empty());
    }

    /** 判断是否需要保存部分回答，降低长回答频繁写库成本并保留断线恢复能力。 */
    private boolean shouldSavePartialAnswer(TaskExecutionState state) {
        return state.content.length() - state.lastSavedAnswerLength >= PARTIAL_ANSWER_SAVE_INTERVAL;
    }

    /** 持久化当前未结束的回答片段，使任务中断后仍能恢复已经生成的内容。 */
    private Mono<Void> savePartialAnswer(TaskStartResult taskStartResult, TaskExecutionState state) {
        String content = state.content.toString();
        state.lastSavedAnswerLength = content.length();
        return taskPersistenceService.savePartialAnswer(taskStartResult.task().getId(),
            taskStartResult.task().getAssistantMessageId(), content, state.context.getExecutorId(),
            state.context.getExecutionVersion());
    }

    /** 将 Agent 结束事件转换为任务持久化结果，统一处理完成、取消和失败。 */
    private TaskResult buildTaskResult(TaskExecutionState state, AgentTaskEvent event) {
        boolean cancelled = "TASK_CANCELLED".equals(event.getErrorCode());
        boolean interrupted = "TASK_HEARTBEAT_TIMEOUT".equals(event.getErrorCode());
        String status = event.getType() == AgentTaskEventType.TASK_COMPLETED
            ? TaskStatus.COMPLETED.name()
            : cancelled ? TaskStatus.CANCELLED.name()
            : interrupted ? TaskStatus.INTERRUPTED.name() : TaskStatus.FAILED.name();
        String answer = event.getAnswer() == null ? state.content.toString() : event.getAnswer();
        int modelRequestCount = state.context == null ? 0 : state.context.getModelRequestCount();
        List<ToolExecutionResult> tools = state.context == null
            ? List.of() : state.context.getToolExecutions();
        String outcome = event.getType() == AgentTaskEventType.TASK_COMPLETED && event.getOutcome() != null
            ? event.getOutcome().name() : null;
        if (event.getType() == AgentTaskEventType.TASK_COMPLETED && outcome == null) {
            throw AgentException.conflict("完成事件缺少任务结果");
        }
        String stopReason = cancelled ? "USER_CANCELLED"
            : interrupted ? "INSTANCE_INTERRUPTED" : null;
        return new TaskResult(status, answer, modelRequestCount, event.getErrorCode(),
            event.getErrorMessage(), outcome, event.getWaitingData(), stopReason, tools);
    }

    /** 更新会话短期上下文，使下一次模型请求只看到有效消息。 */
    private Mono<Void> updateConversationCache(UserRequestContext userContext,
        TaskStartResult taskStartResult, TaskResult taskResult) {
        boolean succeeded = TaskStatus.COMPLETED.name().equals(taskResult.status());
        List<ConversationCacheMessage> messages = new ArrayList<>();
        messages.add(toCacheMessage(taskStartResult.systemMessage(), MessageStatus.COMPLETED.name(),
            false, taskStartResult.systemMessage().getContent()));
        messages.add(toCacheMessage(taskStartResult.userMessage(), MessageStatus.COMPLETED.name(),
            succeeded, taskStartResult.userMessage().getContent()));
        taskResult.toolExecutions().forEach(tool -> messages.add(toolCacheMessage(taskStartResult, tool)));
        messages.add(toCacheMessage(taskStartResult.assistantMessage(), toMessageStatus(taskResult.status()),
            succeeded, taskResult.assistantContent()));
        return conversationCacheService.appendMessages(userContext,
            taskStartResult.task().getConversationId(), messages);
    }

    /** 把数据库消息转换为 Redis 会话缓存模型。 */
    private ConversationCacheMessage toCacheMessage(ConversationMessageEntity message, String status,
        boolean includedInContext, String content) {
        return new ConversationCacheMessage(message.getId(), message.getSequenceNo(), message.getTaskId(),
            message.getPreviousMessageId(), message.getRole(), status, content, includedInContext);
    }

    /** 保存工具调用审计摘要，避免工具回填消息重复进入普通会话历史。 */
    private ConversationCacheMessage toolCacheMessage(TaskStartResult taskStartResult,
        ToolExecutionResult tool) {
        String status = tool.isSuccess() ? MessageStatus.COMPLETED.name() : MessageStatus.FAILED.name();
        return new ConversationCacheMessage(null, taskStartResult.assistantMessage().getSequenceNo(),
            taskStartResult.task().getId(), taskStartResult.userMessage().getId(), "TOOL", status,
            toolResultFormatter.formatForModel(tool), false);
    }

    /** 收敛后台异常，尽量保存任务终态和部分回答，避免客户端永久等待。 */
    private Mono<Void> handleUnexpectedTaskFailure(UserRequestContext userContext,
        TaskStartResult taskStartResult, TaskExecutionState state, Throwable exception) {
        if (state.resultSaved.get()) {
            return Mono.empty();
        }
        log.error("任务执行发生未处理异常，taskId={}", taskStartResult.task().getId(), exception);
        AgentTaskEvent failed = AgentTaskEvent.taskFailed(taskStartResult.task().getId(),
            "AGENT_INTERNAL_ERROR", "Agent 任务执行失败");
        TaskResult taskResult = buildTaskResult(state, failed);
        state.finished.set(true);
        return taskPersistenceService.finishTask(taskStartResult, taskResult)
            .then(updateConversationCache(userContext, taskStartResult, taskResult))
            .onErrorResume(persistException -> {
                log.error("任务失败结果保存异常，taskId={}",
                    taskStartResult.task().getId(), persistException);
                return Mono.empty();
            });
    }

    /** 在任务结束后异步维护长会话摘要，不阻塞当前任务结束。 */
    private void refreshSummaryInBackground(UserRequestContext userContext, String conversationId) {
        Mono<Void> refresh = refreshSummaryAndCache(userContext, conversationId);
        refresh.subscribe(null, exception -> log.warn("异步会话摘要生成失败，conversationId={}",
            conversationId, exception));
    }

    /** 读取消息和旧摘要，生成新摘要后写回 Redis 缓存。 */
    private Mono<Void> refreshSummaryAndCache(UserRequestContext userContext, String conversationId) {
        Mono<List<ConversationMessageEntity>> messages = conversationQueryService
            .listAllMessages(conversationId);
        Mono<Optional<ConversationSummaryEntity>> previousSummary = conversationQueryService
            .findLatestSummary(conversationId);
        Mono<Void> refreshSummary = Mono.zip(messages, previousSummary)
            .flatMap(tuple -> summaryService.refreshSummaryIfNeeded(
                conversationId, tuple.getT1(), tuple.getT2().orElse(null)));
        Mono<Optional<ConversationSummaryEntity>> latestSummary = refreshSummary
            .then(conversationQueryService.findLatestSummary(conversationId));
        return latestSummary.flatMap(optional -> optional
            .map(summary -> conversationCacheService.updateSummary(userContext, conversationId,
                summary.getContent(), summary.getLastSummarizedSequence()))
            .orElseGet(Mono::empty));
    }

    /** 计算历史任务的服务端耗时，供事件缓存清理后的恢复场景展示。 */
    private Long taskElapsedMillis(AgentTaskEntity task) {
        if (task.getStartedAt() == null || task.getCompletedAt() == null) {
            return null;
        }
        return Duration.between(task.getStartedAt(), task.getCompletedAt()).toMillis();
    }

    /** 判断 Agent 事件是否表示任务已经完成或失败。 */
    private boolean isTaskFinished(AgentTaskEvent event) {
        return event.getType() == AgentTaskEventType.TASK_COMPLETED
            || event.getType() == AgentTaskEventType.TASK_FAILED;
    }

    /** 将任务状态映射为会话消息状态，确保完成、失败和取消可以区分。 */
    private String toMessageStatus(String taskStatus) {
        return switch (TaskStatus.valueOf(taskStatus)) {
            case COMPLETED -> MessageStatus.COMPLETED.name();
            case CANCELLED -> MessageStatus.CANCELLED.name();
            case FAILED -> MessageStatus.FAILED.name();
            case INTERRUPTED -> MessageStatus.FAILED.name();
            case RUNNING -> MessageStatus.PENDING.name();
        };
    }

    /** 单次后台执行的可变状态只在对应串行事件链中访问。 */
    private static final class TaskExecutionState {
        private final StringBuilder content = new StringBuilder();
        private final AtomicBoolean finished = new AtomicBoolean();
        private final AtomicBoolean resultSaved = new AtomicBoolean();
        private final AtomicReference<StopReason> stopReason = new AtomicReference<>();
        private AgentExecutionContext context;
        private int lastSavedAnswerLength;
    }

    /** 主动停止原因。 */
    private enum StopReason {
        CANCELLED,
        HEARTBEAT_FAILURE
    }
}
