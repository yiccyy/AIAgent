package com.aiagent.agent.conversation.service;

import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.conversation.entity.ConversationEventEntity;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.tool.model.ToolResult;

import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import com.aiagent.agent.config.database.DatabaseOperationExecutor;

/**
 * 会话事件追加协调器。
 *
 * <p>所有运行期事件都经过这里收敛，固定执行顺序：1、提交 MySQL 权威事件；
 * 2、追加 Redis List 热数据；3、写入当前任务内存上下文。Redis 失败只会让缓存失效，
 * 不回滚已经提交的 MySQL，也不阻断当前任务继续执行。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationEventAppendService {

    private final ConversationEventPersistenceService persistenceService;
    private final ConversationCacheService cacheService;

    private ProblemContextCacheService problemCache;
    private DatabaseOperationExecutor database;

    /** 复用事件追加入口，同步问题缓存，并把 MyBatis 操作交给数据库专用线程池。 */
    @Autowired
    public void configureProblemHistory(ProblemContextCacheService problemCache, DatabaseOperationExecutor database) {
        this.problemCache = problemCache;
        this.database = database;
    }

    /** 保存一轮模型消息，模型决策和工具调用会作为连续事件追加。 */
    public void appendModelMessage(UserRequestContext userContext, AgentExecutionContext context,
        LlmMessage message, int modelRound) {
        if (persistenceService == null || context.getConversationId() == null) {
            context.addModelMessage(message);
            return;
        }
        try {
            List<ConversationEventEntity> events = saveModelMessage(context, message, modelRound);
            context.acceptHistoryEvents(events);
            appendCache(userContext, context.getConversationId(), events, context.getTaskId());
        } catch (Throwable exception) {
            log.error("保存模型会话事件失败，停止当前任务循环，taskId={}",
                context.getTaskId(), exception);
            throw new IllegalStateException("模型会话事件保存失败", exception);
        }
        context.addModelMessage(message);
    }

    /** 保存一整批工具结果，只有 MySQL 和 Redis 处理完成后才回填模型内存。 */
    public void appendToolResults(UserRequestContext userContext, AgentExecutionContext context,
        List<ToolResult> results, int modelRound) {
        if (persistenceService == null || context.getConversationId() == null) {
            context.addToolResponseMessage(results);
            return;
        }
        try {
            List<ConversationEventEntity> events = saveToolResults(context, results, modelRound);
            context.acceptHistoryEvents(events);
            appendCache(userContext, context.getConversationId(), events, context.getTaskId());
        } catch (Throwable exception) {
            log.error("保存工具结果会话事件失败，停止当前任务循环，taskId={}",
                context.getTaskId(), exception);
            throw new IllegalStateException("工具结果会话事件保存失败", exception);
        }
        context.addToolResponseMessage(results);
    }

    /** 在数据库专用线程内保存模型事件，并传递当前执行权。 */
    private List<ConversationEventEntity> saveModelMessage(AgentExecutionContext context, LlmMessage message,
        int round) {
        if (database == null) {
            return persistenceService.appendModelMessage(context.getConversationId(), context.getTaskId(),
                context.getProblemId(), message, round);
        }
        return database.execute(() -> persistenceService.appendModelMessage(context.getConversationId(),
            context.getTaskId(), context.getProblemId(), message, round,
            context.getExecutorId(), context.getExecutionVersion()));
    }

    /** 工具批次在完成持久化后才更新内存位置。 */
    private List<ConversationEventEntity> saveToolResults(AgentExecutionContext context, List<ToolResult> results,
        int round) {
        if (database == null) {
            return persistenceService.appendToolResults(context.getConversationId(), context.getTaskId(),
                context.getProblemId(), results, round);
        }
        return database.execute(() -> persistenceService.appendToolResults(context.getConversationId(),
            context.getTaskId(), context.getProblemId(), results, round,
            context.getExecutorId(), context.getExecutionVersion()));
    }

    /** 将已经提交到 MySQL 的事件追加到 Redis 缓存，供任务开始和缓存修复场景复用。 */
    public void appendEventsToCache(UserRequestContext userContext, String conversationId,
        List<ConversationEventEntity> events, String taskId) {
        appendCache(userContext, conversationId, events, taskId);
    }

    /** Redis 是 MySQL 的热缓存副本，失败时由缓存服务标记失效并等待下一次回源重建。 */
    private void appendCache(UserRequestContext userContext, String conversationId,
        List<ConversationEventEntity> events, String taskId) {
        if (problemCache != null && events != null) {
            problemCache.append(userContext, events);
        }
        if (cacheService == null || userContext == null || events == null || events.isEmpty()) {
            return;
        }
        try {
            cacheService.appendEvents(userContext, conversationId, events);
        } catch (Throwable exception) {
            log.warn("追加会话事件 Redis 缓存失败，taskId={}", taskId, exception);
        }
    }
}
