package com.aiagent.agent.task.service;

import com.aiagent.agent.common.exception.AgentErrorCode;
import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.context.AgentExecutionContextBuilder;
import com.aiagent.agent.conversation.entity.ConversationMessageEntity;
import com.aiagent.agent.conversation.entity.ConversationSummaryEntity;
import com.aiagent.agent.conversation.service.ConversationEventAppendService;
import com.aiagent.agent.conversation.service.ConversationCacheService;
import com.aiagent.agent.conversation.service.ConversationQueryService;
import com.aiagent.agent.conversation.service.ConversationSummaryService;
import com.aiagent.agent.conversation.service.ConversationToolSummaryService;
import com.aiagent.agent.core.AgentLoopService;
import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.observability.HarnessLog;
import com.aiagent.agent.observability.HarnessObserved;
import com.aiagent.agent.observability.TaskFirstTokenMetrics;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.enums.TaskStatus;
import com.aiagent.agent.task.event.AgentTaskEvent;
import com.aiagent.agent.task.event.AgentTaskEventType;
import com.aiagent.agent.task.event.TaskEventService;
import com.aiagent.agent.task.model.TaskResult;
import com.aiagent.agent.task.model.TaskStartResult;
import com.aiagent.agent.tool.model.ToolExecutionResult;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 执行已经创建好的排障任务。
 *
 * <p>这是真正的任务执行主线：1、取得任务执行权；2、构建 Agent 上下文；
 * 3、运行模型与工具循环；4、保存并发布事件；5、保存任务结果和会话缓存。</p>
 *
 * <p>阅读导航：先看 {@link #buildContextAndRunAgentLoop}，再跳到
 * {@code AgentLoopService.executeLoop}，那里是消息、模型和工具的最小闭环。</p>
 *
 * <p>任务创建和 SSE 连接由 {@link TaskLifecycleService} 负责，本类只负责一次任务的执行，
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
    private final TaskEventService taskEventService;
    private final ConversationCacheService conversationCacheService;
    private final ConversationEventAppendService conversationEventAppendService;
    private final ConversationSummaryService summaryService;
    private final ConversationToolSummaryService toolSummaryService;
    private final AgentLoopService agentLoopService;
    private final TaskHeartbeatService taskHeartbeatService;
    private final TaskFailureAnswerService taskFailureAnswerService;
    private final TaskFirstTokenMetrics taskFirstTokenMetrics;

    /**
     * 执行一项任务，是任务执行线程的主入口。
     *
     * <p>执行步骤：1、取得任务执行权；2、构建 messages；3、进入 Agent 主循环；
     * 4、逐条保存和发布事件；5、保存任务终态、会话缓存并释放会话锁。</p>
     * <p>模型和工具调用发生在各自专用线程池，数据库事务只包围本地数据库写入。</p>
     */
    @HarnessObserved(event = "TASK_RUN")
    public void runTask(UserRequestContext userContext, TaskStartResult taskStartResult) {
        TaskExecutionState state = new TaskExecutionState();
        try {
            if (!taskPersistenceService.tryGetTaskExecutionPermission(taskStartResult.task().getId(), EXECUTOR_ID)) {
                throw AgentException.conflict("任务执行权已被其他实例占用");
            }
            taskStartResult.task().setCurrentExecutorId(EXECUTOR_ID);
            HarnessLog.event("TASK_STARTED", taskStartResult.task().getId())
                .field("conversationId", taskStartResult.task().getConversationId())
                .field("executorId", EXECUTOR_ID)
                .field("executionVersion", taskStartResult.task().getExecutionVersion()).info();
            state.heartbeatHandle = taskHeartbeatService.start(taskStartResult.task().getId(),
                EXECUTOR_ID, taskStartResult.task().getExecutionVersion());
            appendInitialUserEventToCache(userContext, taskStartResult);
            AgentExecutionContext context = contextBuilder.buildContext(userContext, taskStartResult);
            state.context = context;
            HarnessLog.event("CONTEXT_READY", context.getTaskId())
                .field("messageCount", context.getMessages().size()).field("mode", context.getMode()).info();
            agentLoopService.runMainLoop(context, userContext,
                event -> saveAndPublishEvent(userContext, taskStartResult, state, event),
                () -> shouldStopTask(taskStartResult.task().getId(), state));
            publishStoppedEventIfNeeded(userContext, taskStartResult, state);
        } catch (Throwable exception) {
            handleUnexpectedTaskFailure(userContext, taskStartResult, state, exception);
        } finally {
            // 任务生成结束仅补充分类，首段测量交给实际SSE投递端收口，避免抢先清理。
            taskFirstTokenMetrics.generationFinished(taskStartResult.task().getId(), state.terminalEvent);
            closeHeartbeat(state);
            refreshSummaryAfterTask(userContext, taskStartResult, state);
        }
    }

    /**
     * 保存单条任务事件，并在任务结束时收敛 TTFT 观测。
     *
     * <p>执行步骤：1、累积回答并按需保存；2、非终态事件直接可靠发布；
     * 3、终态先提交任务结果再发布；4、保存终态分类供统一观测收敛。</p>
     *
     * <p>为什么终态先落库：避免客户端先看到数据库中尚不存在的结束状态。</p>
     */
    private void saveAndPublishEvent(UserRequestContext userContext, TaskStartResult taskStartResult,
        TaskExecutionState state, AgentTaskEvent event) {
        if (event.getType() == AgentTaskEventType.CONTENT_DELTA && event.getContent() != null) {
            state.content.append(event.getContent());
        }
        if (shouldSavePartialAnswer(state)) {
            savePartialAnswer(taskStartResult, state);
        }
        if (!isTaskFinished(event)) {
            taskEventService.appendEvent(taskStartResult.task().getId(), state.context.getExecutorId(),
                state.context.getExecutionVersion(), event);
            return;
        }
        state.terminalEvent = event;
        state.finished.set(true);
        TaskResult taskResult = buildTaskResult(state, event);
        if (!taskPersistenceService.finishTask(taskStartResult, taskResult)) {
            state.resultSaved.set(true);
            return;
        }
        state.resultSaved.set(true);
        state.summaryRefreshNeeded = true;
        appendTerminalEventsToCache(userContext, taskStartResult);
        taskEventService.appendTerminalEvent(taskStartResult.task().getId(), event);
    }

    /** 任务进入模型循环前追加用户事件缓存，避免 Redis 缺少本轮用户消息。 */
    private void appendInitialUserEventToCache(UserRequestContext userContext, TaskStartResult taskStartResult) {
        try {
            conversationEventAppendService.appendEventsToCache(userContext, taskStartResult.task().getConversationId(),
                conversationQueryService.listTaskEvents(taskStartResult.task().getId()),
                taskStartResult.task().getId());
        } catch (Throwable exception) {
            log.warn("追加用户会话事件 Redis 缓存失败，taskId={}",
                taskStartResult.task().getId(), exception);
        }
    }

    /** 只补偿终态事务中新产生的事件，正常事件已经由事件处理器即时写入缓存。 */
    private void appendTerminalEventsToCache(UserRequestContext userContext,
        TaskStartResult taskStartResult) {
        try {
            conversationEventAppendService.appendEventsToCache(userContext,
                taskStartResult.task().getConversationId(),
                conversationQueryService.listTaskEvents(taskStartResult.task().getId()),
                taskStartResult.task().getId());
        } catch (Throwable exception) {
            log.warn("补偿终态会话事件 Redis 缓存失败，taskId={}",
                taskStartResult.task().getId(), exception);
        }
    }

    /** 只在模型轮次之间检查取消和租约失效，避免在事务或外部工具调用中强行中断。 */
    private boolean shouldStopTask(String taskId, TaskExecutionState state) {
        if (taskQueryService.isCancellationRequested(taskId)) {
            state.stopReason.compareAndSet(null, StopReason.CANCELLED);
            return true;
        }
        if (state.heartbeatHandle != null && state.heartbeatHandle.isLeaseLost()) {
            state.stopReason.compareAndSet(null, StopReason.HEARTBEAT_FAILURE);
            return true;
        }
        return false;
    }

    /** 保存取消或执行权失效事件；已经保存终态时不重复覆盖任务结果。 */
    private void publishStoppedEventIfNeeded(UserRequestContext userContext, TaskStartResult taskStartResult,
        TaskExecutionState state) {
        if (state.finished.get() || state.stopReason.get() == null) {
            return;
        }
        String errorCode = state.stopReason.get() == StopReason.CANCELLED
            ? "TASK_CANCELLED" : "TASK_HEARTBEAT_TIMEOUT";
        String message = state.stopReason.get() == StopReason.CANCELLED
            ? "任务已取消" : "任务心跳更新失败，请重试";
        AgentTaskEvent event = AgentTaskEvent.taskFailed(taskStartResult.task().getId(), errorCode, message,
            taskElapsedMillis(taskStartResult.task()));
        saveAndPublishEvent(userContext, taskStartResult, state, event);
    }

    /** 任务主线发生未处理异常时，尽量保存失败终态，避免客户端永久等待。 */
    private void handleUnexpectedTaskFailure(UserRequestContext userContext, TaskStartResult taskStartResult,
        TaskExecutionState state, Throwable exception) {
        if (state.resultSaved.get()) {
            return;
        }
        String taskId = taskStartResult.task().getId();
        boolean cancellationRequested = isCancellationRequestedSafely(taskId);
        AgentTaskEvent failed;
        if (cancellationRequested) {
            // 取消请求可能在模型调用进行中到达，随后追加事件会因执行权失效抛错，必须归类为取消而不是系统失败。
            state.stopReason.compareAndSet(null, StopReason.CANCELLED);
            failed = AgentTaskEvent.taskFailed(taskId, "TASK_CANCELLED", "任务已取消",
                taskElapsedMillis(taskStartResult.task()));
            log.info("任务在模型调用返回前收到取消请求，按取消终态收敛，taskId={}", taskId);
        } else {
            log.error("任务执行发生未处理异常，taskId={}", taskId, exception);
            HarnessLog.event("TASK_EXECUTION_FAILED", taskId)
                .field("exceptionType", exception.getClass().getSimpleName()).error();
            failed = buildFailureEvent(taskId, exception, state.context);
        }
        state.terminalEvent = failed;
        try {
            if (state.context == null) {
                boolean saved = taskPersistenceService.finishTask(taskStartResult, buildTaskResult(state, failed));
                if (!saved) {
                    state.resultSaved.set(true);
                    return;
                }
                state.resultSaved.set(true);
                taskEventService.appendTerminalEvent(taskStartResult.task().getId(), failed);
            } else {
                saveAndPublishEvent(userContext, taskStartResult, state, failed);
            }
        } catch (Throwable persistException) {
            log.error("任务失败结果保存异常，taskId={}", taskStartResult.task().getId(), persistException);
            HarnessLog.event("TASK_RESULT_SAVE_FAILED", taskStartResult.task().getId())
                .field("exceptionType", persistException.getClass().getSimpleName()).error();
        }
    }

    /** 查询取消标记失败时保留原始异常路径，避免错误查询再次遮蔽任务终态收敛。 */
    private boolean isCancellationRequestedSafely(String taskId) {
        try {
            return taskQueryService.isCancellationRequested(taskId);
        } catch (Throwable queryException) {
            log.warn("查询任务取消标记失败，继续按原始异常处理，taskId={}", taskId, queryException);
            return false;
        }
    }

    /** 将已知依赖异常保留给客户端，未知异常统一隐藏底层细节。 */
    private AgentTaskEvent buildFailureEvent(String taskId, Throwable exception, AgentExecutionContext context) {
        if (exception instanceof AgentException agentException) {
            if (agentException.getErrorCode() == AgentErrorCode.MODEL_PROTOCOL_FAILURE) {
                String answer = taskFailureAnswerService.renderModelProtocolFailure(context);
                return AgentTaskEvent.taskFailed(taskId, agentException.getErrorCode().getCode(),
                    agentException.getMessage(), answer, context.getRequestElapsedMillis());
            }
            return AgentTaskEvent.taskFailed(taskId, agentException.getErrorCode().name(), agentException.getMessage());
        }
        return AgentTaskEvent.taskFailed(taskId, "AGENT_INTERNAL_ERROR", "Agent 任务执行失败");
    }

    /** 保存部分回答，复用原有执行权校验和事务边界。 */
    private void savePartialAnswer(TaskStartResult taskStartResult, TaskExecutionState state) {
        String content = state.content.toString();
        state.lastSavedAnswerLength = content.length();
        taskPersistenceService.savePartialAnswer(taskStartResult.task().getId(),
            taskStartResult.assistantMessage().getId(), content, state.context.getExecutorId(),
            state.context.getExecutionVersion());
    }

    /** 任务终态和会话锁都处理完成后再刷新摘要，避免摘要模型调用延长会话锁占用。 */
    private void refreshSummaryAfterTask(UserRequestContext userContext, TaskStartResult taskStartResult,
        TaskExecutionState state) {
        // 问题模式已在压缩成功时保存完整历史，不能在任务结束后再走另一套摘要刷新。
        if (taskStartResult.task().getProblemId() != null) {
            return;
        }
        if (!state.summaryRefreshNeeded
            && (state.context == null || !state.context.isToolSummaryRefreshNeeded())) {
            return;
        }
        refreshSummary(userContext, taskStartResult.task().getConversationId(), state);
    }

    /** 刷新文本摘要和工具摘要；摘要失败只记录日志，不影响已经提交的任务结果。 */
    private void refreshSummary(UserRequestContext userContext, String conversationId, TaskExecutionState state) {
        try {
            ConversationSummaryEntity previous = conversationQueryService.findLatestSummary(conversationId)
                .orElse(null);
            if (state.summaryRefreshNeeded) {
                List<ConversationMessageEntity> messages = conversationQueryService.listAllMessages(conversationId);
                summaryService.refreshSummaryIfNeeded(conversationId, messages, previous);
            }
            if (state.context != null && state.context.isToolSummaryRefreshNeeded()) {
                toolSummaryService.refreshAfterCompression(userContext, conversationId,
                    state.context.getToolSummary());
            }
            conversationQueryService.findLatestSummary(conversationId).ifPresent(summary ->
                conversationCacheService.updateSummary(userContext, conversationId, summary.getContent(),
                    summary.getToolSummary(), summary.getLastSummarizedSequence()));
        } catch (Throwable exception) {
            log.warn("会话摘要刷新失败，conversationId={}", conversationId, exception);
        }
    }

    /** 判断是否需要保存部分回答，降低长回答频繁写库成本并保留断线恢复能力。 */
    private boolean shouldSavePartialAnswer(TaskExecutionState state) {
        return state.content.length() - state.lastSavedAnswerLength >= PARTIAL_ANSWER_SAVE_INTERVAL;
    }

    /** 任务结束时停止独立心跳，避免已完成任务继续刷新执行租约。 */
    private void closeHeartbeat(TaskExecutionState state) {
        if (state.heartbeatHandle != null) {
            state.heartbeatHandle.close();
        }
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
        if (answer == null || answer.isBlank()) {
            answer = taskFailureAnswerService.renderTaskStopped(state.context, event.getErrorMessage());
        }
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
            event.getErrorMessage(), outcome, event.getWaitingData(), stopReason, tools,
            Boolean.TRUE.equals(event.getChatResponse()));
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

    /** 单次任务执行的可变状态只在对应串行执行线程中访问。 */
    private static final class TaskExecutionState {
        private final StringBuilder content = new StringBuilder();
        private final AtomicBoolean finished = new AtomicBoolean();
        private final AtomicBoolean resultSaved = new AtomicBoolean();
        private final AtomicReference<StopReason> stopReason = new AtomicReference<>();
        private AgentExecutionContext context;
        private int lastSavedAnswerLength;
        private TaskHeartbeatService.TaskHeartbeatHandle heartbeatHandle;
        private AgentTaskEvent terminalEvent;
        private boolean summaryRefreshNeeded;
    }

    /** 主动停止原因。 */
    private enum StopReason {
        CANCELLED,
        HEARTBEAT_FAILURE
    }
}
