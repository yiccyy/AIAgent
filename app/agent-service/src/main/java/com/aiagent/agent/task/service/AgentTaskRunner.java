package com.aiagent.agent.task.service;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.common.user.UserRequestContext;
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
import com.aiagent.agent.task.model.TaskResult;
import com.aiagent.agent.task.model.TaskStartResult;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.service.ToolResultFormatter;

import java.time.Duration;
import java.util.ArrayList;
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
    private final ConversationTaskLockService conversationTaskLockService;
    private final TaskCancellationService taskCancellationService;
    private final TaskEventService taskEventService;
    private final ConversationCacheService conversationCacheService;
    private final ConversationSummaryService summaryService;
    private final AgentLoopService agentLoopService;
    private final ToolResultFormatter toolResultFormatter;
    private final TaskHeartbeatService taskHeartbeatService;

    /**
     * 执行一项任务，是任务执行线程的主入口。
     *
     * <p>执行步骤：1、取得任务执行权；2、构建 messages；3、进入 Agent 主循环；
     * 4、逐条保存和发布事件；5、保存任务终态、会话缓存并释放会话锁。</p>
     * <p>模型和工具调用发生在各自专用线程池，数据库事务只包围本地数据库写入。</p>
     */
    public void runTask(UserRequestContext userContext, TaskStartResult taskStartResult,
        String lockToken) {
        TaskExecutionState state = new TaskExecutionState();
        try {
            if (!taskPersistenceService.tryGetTaskExecutionPermission(taskStartResult.task().getId(), EXECUTOR_ID)) {
                throw AgentException.conflict("任务执行权已被其他实例占用");
            }
            taskStartResult.task().setCurrentExecutorId(EXECUTOR_ID);
            state.heartbeatHandle = taskHeartbeatService.start(userContext, taskStartResult.task().getId(),
                taskStartResult.task().getConversationId(), lockToken, EXECUTOR_ID,
                taskStartResult.task().getExecutionVersion());
            AgentExecutionContext context = contextBuilder.buildContext(userContext, taskStartResult);
            state.context = context;
            agentLoopService.runMainLoop(context,
                event -> saveAndPublishEvent(userContext, taskStartResult, state, event),
                () -> shouldStopTask(taskStartResult.task().getId(), state));
            publishStoppedEventIfNeeded(userContext, taskStartResult, state);
        } catch (Throwable exception) {
            handleUnexpectedTaskFailure(userContext, taskStartResult, state, exception);
        } finally {
            closeHeartbeat(state);
            releaseTaskLock(userContext, taskStartResult, lockToken);
            refreshSummaryAfterTask(userContext, taskStartResult, state);
        }
    }

    /** 保存单条事件；终态先提交任务结果，再发布结束通知，
     * 避免客户端先看到未落库的任务状态。 */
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
        state.finished.set(true);
        TaskResult taskResult = buildTaskResult(state, event);
        if (!taskPersistenceService.finishTask(taskStartResult, taskResult)) {
            state.resultSaved.set(true);
            return;
        }
        state.resultSaved.set(true);
        state.summaryRefreshNeeded = true;
        updateConversationCache(userContext, taskStartResult, taskResult);
        taskEventService.appendTerminalEvent(taskStartResult.task().getId(), event);
    }

    /** 只在模型轮次之间检查取消和租约失效，避免在事务或外部工具调用中强行中断。 */
    private boolean shouldStopTask(String taskId, TaskExecutionState state) {
        if (taskCancellationService.isCancellationRequested(taskId)
            || taskQueryService.isCancellationRequested(taskId)) {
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
        log.error("任务执行发生未处理异常，taskId={}", taskStartResult.task().getId(), exception);
        AgentTaskEvent failed = buildFailureEvent(taskStartResult.task().getId(), exception);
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
        }
    }

    /** 将已知依赖异常保留给客户端，未知异常统一隐藏底层细节。 */
    private AgentTaskEvent buildFailureEvent(String taskId, Throwable exception) {
        if (exception instanceof AgentException agentException) {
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

    /** 更新会话缓存；缓存故障只记录日志，不影响已经提交的任务结果。 */
    private void updateConversationCache(UserRequestContext userContext, TaskStartResult taskStartResult,
        TaskResult taskResult) {
        try {
            boolean succeeded = TaskStatus.COMPLETED.name().equals(taskResult.status());
            List<ConversationCacheMessage> messages = new ArrayList<>();
            messages.add(toCacheMessage(taskStartResult.systemMessage(), MessageStatus.COMPLETED.name(),
                false, taskStartResult.systemMessage().getContent()));
            messages.add(toCacheMessage(taskStartResult.userMessage(), MessageStatus.COMPLETED.name(),
                succeeded, taskStartResult.userMessage().getContent()));
            taskResult.toolExecutions().forEach(tool -> messages.add(toolCacheMessage(taskStartResult, tool)));
            messages.add(toCacheMessage(taskStartResult.assistantMessage(), toMessageStatus(taskResult.status()),
                succeeded, taskResult.assistantContent()));
            conversationCacheService.appendMessages(userContext,
                taskStartResult.task().getConversationId(), messages);
        } catch (Throwable exception) {
            log.warn("更新会话缓存失败，taskId={}", taskStartResult.task().getId(), exception);
        }
    }

    /** 任务终态和会话锁都处理完成后再刷新摘要，避免摘要模型调用延长会话锁占用。 */
    private void refreshSummaryAfterTask(UserRequestContext userContext, TaskStartResult taskStartResult,
        TaskExecutionState state) {
        if (!state.summaryRefreshNeeded) {
            return;
        }
        refreshSummary(userContext, taskStartResult.task().getConversationId());
    }

    /** 刷新会话摘要；摘要失败只记录日志，不影响已经提交的任务结果。 */
    private void refreshSummary(UserRequestContext userContext, String conversationId) {
        try {
            List<ConversationMessageEntity> messages = conversationQueryService.listAllMessages(conversationId);
            ConversationSummaryEntity previous = conversationQueryService.findLatestSummary(conversationId)
                .orElse(null);
            summaryService.refreshSummaryIfNeeded(conversationId, messages, previous);
            conversationQueryService.findLatestSummary(conversationId).ifPresent(summary ->
                conversationCacheService.updateSummary(userContext, conversationId, summary.getContent(),
                    summary.getLastSummarizedSequence()));
        } catch (Throwable exception) {
            log.warn("会话摘要刷新失败，conversationId={}", conversationId, exception);
        }
    }

    /** 释放会话锁，释放失败不能覆盖已经保存的任务结果。 */
    private void releaseTaskLock(UserRequestContext userContext, TaskStartResult taskStartResult,
        String lockToken) {
        try {
            conversationTaskLockService.releaseTaskLock(userContext,
                taskStartResult.task().getConversationId(), lockToken);
        } catch (Throwable exception) {
            log.error("释放会话任务锁失败，taskId={}", taskStartResult.task().getId(), exception);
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
            event.getAnswerClaims());
    }

    /** 把数据库消息转换为 Redis 会话缓存模型。 */
    private ConversationCacheMessage toCacheMessage(ConversationMessageEntity message, String status,
        boolean includedInContext, String content) {
        return new ConversationCacheMessage(message.getId(), message.getSequenceNo(), message.getTaskId(),
            message.getProblemId(), message.getPreviousMessageId(), message.getRole(), status, content,
            includedInContext);
    }

    /** 保存工具调用审计摘要，避免工具回填消息重复进入普通会话历史。 */
    private ConversationCacheMessage toolCacheMessage(TaskStartResult taskStartResult,
        ToolExecutionResult tool) {
        String status = tool.isSuccess() ? MessageStatus.COMPLETED.name() : MessageStatus.FAILED.name();
        return new ConversationCacheMessage(null, taskStartResult.assistantMessage().getSequenceNo(),
            taskStartResult.task().getId(), taskStartResult.task().getProblemId(),
            taskStartResult.userMessage().getId(), "TOOL", status,
            toolResultFormatter.formatForModel(tool), false);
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

    /** 单次任务执行的可变状态只在对应串行执行线程中访问。 */
    private static final class TaskExecutionState {
        private final StringBuilder content = new StringBuilder();
        private final AtomicBoolean finished = new AtomicBoolean();
        private final AtomicBoolean resultSaved = new AtomicBoolean();
        private final AtomicReference<StopReason> stopReason = new AtomicReference<>();
        private AgentExecutionContext context;
        private int lastSavedAnswerLength;
        private TaskHeartbeatService.TaskHeartbeatHandle heartbeatHandle;
        private boolean summaryRefreshNeeded;
    }

    /** 主动停止原因。 */
    private enum StopReason {
        CANCELLED,
        HEARTBEAT_FAILURE
    }
}
