package com.aiagent.agent.conversation.service;

import com.aiagent.agent.conversation.entity.ConversationEntity;
import com.aiagent.agent.conversation.entity.ConversationEventEntity;
import com.aiagent.agent.conversation.enums.ConversationEventType;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.tool.model.ToolResult;
import com.aiagent.agent.tool.model.ToolExecutionResult;

import com.aiagent.agent.common.exception.AgentException;
import java.util.Objects;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 会话事件持久化服务。
 *
 * <p>MySQL 事件先于 Redis 成为权威事实；事件序号在会话行锁内分配，
 * 保证并发任务不会得到重复的会话顺序。</p>
 */
@Service
@RequiredArgsConstructor
public class ConversationEventPersistenceService {

    private final ConversationMapper conversationMapper;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    /** 保存一次任务的用户输入、工具交互和最终回答，事件顺序保持可重放。 */
    public List<ConversationEventEntity> appendTaskEvents(AgentTaskEntity task, String userContent,
        List<ToolExecutionResult> tools, String assistantContent, String status) {
        List<ConversationEventEntity> saved = transactionTemplate.execute(transaction -> {
            return appendTaskEventsInCurrentTransaction(task, userContent, tools, assistantContent, status);
        });
        return saved == null ? List.of() : List.copyOf(saved);
    }

    /** 在任务终态事务中写入事件，保证任务结果和事件不会出现单边提交。 */
    public List<ConversationEventEntity> appendTaskEventsInCurrentTransaction(AgentTaskEntity task,
        String userContent, List<ToolExecutionResult> tools, String assistantContent, String status) {
        List<ConversationEventEntity> existing = conversationMapper.listTaskConversationEvents(task.getId());
        List<ConversationEventEntity> events = new ArrayList<>();
        boolean hasUserEvent = existing.stream().anyMatch(event ->
            ConversationEventType.USER_MESSAGE.name().equals(event.getEventType()));
        if (!hasUserEvent) {
            events.add(message(task, ConversationEventType.USER_MESSAGE, "USER", userContent, status));
        }
        boolean hasAssistantMessage = existing.stream().anyMatch(event ->
            ConversationEventType.ASSISTANT_MESSAGE.name().equals(event.getEventType()));
        if (!hasAssistantMessage) {
            events.add(message(task, ConversationEventType.ASSISTANT_MESSAGE, "ASSISTANT", assistantContent, status));
        }
        appendMissingToolResults(task, existing, tools, events);
        appendInCurrentTransaction(task.getConversationId(), events);
        return events;
    }

    /** 保存一轮模型消息及其工具调用，确保工具执行前已经记录模型决策。 */
    public List<ConversationEventEntity> appendModelMessage(String conversationId, String taskId, String problemId,
        LlmMessage message, int modelRound) {
        return appendModelMessage(conversationId, taskId, problemId, message, modelRound, null, 0);
    }

    /** 在同一事务中校验执行权并保存事件，避免旧实例污染后续任务历史。 */
    public List<ConversationEventEntity> appendModelMessage(String conversationId, String taskId, String problemId,
        LlmMessage message, int modelRound, String executorId, long executionVersion) {
        List<ConversationEventEntity> saved = transactionTemplate.execute(transaction -> {
            validateExecutor(taskId, executorId, executionVersion);
            List<ConversationEventEntity> events = new ArrayList<>();
            ConversationEventEntity assistant = new ConversationEventEntity();
            assistant.setTaskId(taskId);
            assistant.setProblemId(problemId);
            assistant.setEventType(ConversationEventType.ASSISTANT_MESSAGE.name());
            assistant.setRole("ASSISTANT");
            assistant.setModelRound(modelRound);
            assistant.setContent(message.content());
            assistant.setStatus("COMPLETED");
            events.add(assistant);
            for (int index = 0; index < message.toolCalls().size(); index++) {
                var call = message.toolCalls().get(index);
                ConversationEventEntity toolCall = new ConversationEventEntity();
                toolCall.setTaskId(taskId);
                toolCall.setProblemId(problemId);
                toolCall.setEventType(ConversationEventType.TOOL_CALL.name());
                toolCall.setRole("ASSISTANT");
                toolCall.setModelRound(modelRound);
                toolCall.setToolBatchNo(1);
                toolCall.setCallIndex(index);
                toolCall.setToolCallId(call.id());
                toolCall.setToolName(call.name());
                toolCall.setToolArgumentsJson(call.arguments());
                toolCall.setStatus("COMPLETED");
                events.add(toolCall);
            }
            appendInCurrentTransaction(conversationId, events);
            return events;
        });
        return saved == null ? List.of() : List.copyOf(saved);
    }

    /** 在任务创建事务中先写入用户事件，保证后续模型事件的顺序从用户输入开始。 */
    public void appendUserEventInCurrentTransaction(AgentTaskEntity task, String content) {
        ConversationEventEntity event = message(task, ConversationEventType.USER_MESSAGE, "USER", content,
            "COMPLETED");
        appendInCurrentTransaction(task.getConversationId(), List.of(event));
        task.setContextEventSequence(event.getSequenceNo());
    }

    /** 保存整批工具结果，顺序沿用模型返回的工具调用位置。 */
    public List<ConversationEventEntity> appendToolResults(String conversationId, String taskId, String problemId,
        List<ToolResult> results, int modelRound) {
        return appendToolResults(conversationId, taskId, problemId, results, modelRound, null, 0);
    }

    /** 在同一事务中校验执行权并保存事件，避免旧实例污染后续任务历史。 */
    public List<ConversationEventEntity> appendToolResults(String conversationId, String taskId, String problemId,
        List<ToolResult> results, int modelRound, String executorId, long executionVersion) {
        List<ConversationEventEntity> saved = transactionTemplate.execute(transaction -> {
            validateExecutor(taskId, executorId, executionVersion);
            List<ConversationEventEntity> events = new ArrayList<>();
            for (int index = 0; index < results.size(); index++) {
                ToolResult result = results.get(index);
                ConversationEventEntity event = new ConversationEventEntity();
                event.setTaskId(taskId);
                event.setProblemId(problemId);
                event.setEventType(ConversationEventType.TOOL_RESULT.name());
                event.setRole("TOOL");
                event.setModelRound(modelRound);
                event.setToolBatchNo(1);
                event.setCallIndex(index);
                event.setToolCallId(result.toolCallId());
                event.setToolName(result.toolName());
                event.setContent(result.content());
                event.setSnapshotKey(result.snapshotKey());
                event.setStatus("COMPLETED");
                events.add(event);
            }
            appendInCurrentTransaction(conversationId, events);
            return events;
        });
        return saved == null ? List.of() : List.copyOf(saved);
    }


    /** 在已有事务中按会话顺序追加事件，不重新开启事务。 */
    public void appendInCurrentTransaction(String conversationId, List<ConversationEventEntity> events) {
        if (events == null || events.isEmpty()) {
            return;
        }
        ConversationEntity conversation = conversationMapper.lockConversationById(conversationId);
        if (conversation == null) {
            throw new IllegalStateException("会话不存在，无法写入事件");
        }
        long nextSequence = conversation.getNextEventSequence() <= 0 ? 1 : conversation.getNextEventSequence();
        Instant now = clock.instant();
        for (ConversationEventEntity event : events) {
            event.setConversationId(conversationId);
            event.setSequenceNo(nextSequence++);
            if (event.getCreatedAt() == null) {
                event.setCreatedAt(now);
            }
            conversationMapper.insertConversationEvent(event);
        }
        conversationMapper.updateNextEventSequence(conversationId, nextSequence, now);
    }

    /** 当前执行实例才能追加事件；旧测试入口没有执行实例时维持原有行为。 */
    private void validateExecutor(String taskId, String executorId, long executionVersion) {
        if (executorId == null) {
            return;
        }
        AgentTaskEntity task = conversationMapper.lockTask(taskId);
        if (task == null || !"RUNNING".equals(task.getStatus()) || task.isCancelRequested()
            || !Objects.equals(executorId, task.getCurrentExecutorId())
            || executionVersion != task.getExecutionVersion()
            || task.getExecutionDeadlineAt() == null || !task.getExecutionDeadlineAt().isAfter(clock.instant())) {
            throw AgentException.conflict("当前实例已经失去任务执行权，不能追加历史事件");
        }
    }

    private ConversationEventEntity message(AgentTaskEntity task, ConversationEventType type,
        String role, String content, String status) {
        ConversationEventEntity event = base(task, type, role, status);
        event.setContent(content == null ? "" : content);
        return event;
    }

    private ConversationEventEntity base(AgentTaskEntity task, ConversationEventType type, String role,
        String status) {
        ConversationEventEntity event = new ConversationEventEntity();
        event.setTaskId(task.getId());
        event.setProblemId(task.getProblemId());
        event.setEventType(type.name());
        event.setRole(role);
        event.setStatus(status == null ? "COMPLETED" : status);
        return event;
    }

    /** 终态补偿时补齐尚未落库的工具结果，避免工具历史只存在于任务结果表。 */
    private void appendMissingToolResults(AgentTaskEntity task, List<ConversationEventEntity> existing,
        List<ToolExecutionResult> tools, List<ConversationEventEntity> events) {
        if (tools == null || tools.isEmpty()) {
            return;
        }
        for (ToolExecutionResult result : tools) {
            boolean alreadySaved = existing.stream().anyMatch(event ->
                ConversationEventType.TOOL_RESULT.name().equals(event.getEventType())
                    && result.getToolCallId().equals(event.getToolCallId()));
            if (alreadySaved) {
                continue;
            }
            ConversationEventEntity event = base(task, ConversationEventType.TOOL_RESULT, "TOOL",
                result.getStatus() == null ? "COMPLETED" : result.getStatus().name());
            event.setToolCallId(result.getToolCallId());
            event.setToolName(result.getToolName());
            event.setSnapshotKey(result.getSnapshotKey());
            event.setContent(formatToolResult(result));
            events.add(event);
        }
    }

    /** 终态补偿没有模型格式化器时仍保留状态、描述和结构化结果。 */
    private String formatToolResult(ToolExecutionResult result) {
        StringBuilder content = new StringBuilder();
        if (result.getDescription() != null && !result.getDescription().isBlank()) {
            content.append(result.getDescription());
        }
        if (result.getResult() != null && !result.getResult().isNull()) {
            if (content.length() > 0) {
                content.append("\n");
            }
            content.append(result.getResult());
        }
        return content.toString();
    }
}
