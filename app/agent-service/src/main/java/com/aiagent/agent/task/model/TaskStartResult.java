package com.aiagent.agent.task.model;

import com.aiagent.agent.conversation.entity.ConversationMessageEntity;
import com.aiagent.agent.conversation.enums.ConversationMode;
import com.aiagent.agent.task.entity.AgentTaskEntity;

import lombok.EqualsAndHashCode;
import lombok.ToString;

/**
 * 数据库创建任务后返回任务和三条基础消息。
 */
@EqualsAndHashCode
@ToString
public final class TaskStartResult {

    private final AgentTaskEntity task;
    private final ConversationMode mode;
    private final ConversationMessageEntity systemMessage;
    private final ConversationMessageEntity userMessage;
    private final ConversationMessageEntity assistantMessage;
    private final boolean existingTask;
    private final boolean titleGenerationNeeded;

    public TaskStartResult(AgentTaskEntity task, ConversationMessageEntity systemMessage,
        ConversationMessageEntity userMessage, ConversationMessageEntity assistantMessage,
        boolean existingTask) {
        this.task = task;
        this.mode = null;
        this.systemMessage = systemMessage;
        this.userMessage = userMessage;
        this.assistantMessage = assistantMessage;
        this.existingTask = existingTask;
        this.titleGenerationNeeded = false;
    }

    public TaskStartResult(AgentTaskEntity task, ConversationMode mode,
        ConversationMessageEntity systemMessage, ConversationMessageEntity userMessage,
        ConversationMessageEntity assistantMessage, boolean existingTask) {
        this.task = task;
        this.mode = mode;
        this.systemMessage = systemMessage;
        this.userMessage = userMessage;
        this.assistantMessage = assistantMessage;
        this.existingTask = existingTask;
        this.titleGenerationNeeded = false;
    }

    /** 创建包含自动标题决策的新任务结果。 */
    private TaskStartResult(AgentTaskEntity task, ConversationMode mode,
        ConversationMessageEntity systemMessage, ConversationMessageEntity userMessage,
        ConversationMessageEntity assistantMessage, boolean existingTask,
        boolean titleGenerationNeeded) {
        this.task = task;
        this.mode = mode;
        this.systemMessage = systemMessage;
        this.userMessage = userMessage;
        this.assistantMessage = assistantMessage;
        this.existingTask = existingTask;
        this.titleGenerationNeeded = titleGenerationNeeded;
    }

    /** 1、接收新任务和基础消息；2、标记为本次请求新建的任务。 */
    public static TaskStartResult created(AgentTaskEntity task, ConversationMessageEntity systemMessage,
        ConversationMessageEntity userMessage, ConversationMessageEntity assistantMessage) {
        return created(task, null, systemMessage, userMessage, assistantMessage);
    }

    /** 1、接收新任务和会话模式；2、标记为本次请求新建的任务。 */
    public static TaskStartResult created(AgentTaskEntity task, ConversationMode mode,
        ConversationMessageEntity systemMessage, ConversationMessageEntity userMessage,
        ConversationMessageEntity assistantMessage) {
        return new TaskStartResult(task, mode, systemMessage, userMessage, assistantMessage, false);
    }

    /** 1、接收新任务；2、记录是否需要异步生成语义标题。 */
    public static TaskStartResult created(AgentTaskEntity task, ConversationMode mode,
        ConversationMessageEntity systemMessage, ConversationMessageEntity userMessage,
        ConversationMessageEntity assistantMessage, boolean titleGenerationNeeded) {
        return new TaskStartResult(task, mode, systemMessage, userMessage, assistantMessage,
            false, titleGenerationNeeded);
    }

    /** 1、接收已有任务；2、标记为重复请求，不重复创建消息。 */
    public static TaskStartResult existing(AgentTaskEntity task) {
        return new TaskStartResult(task, null, null, null, true);
    }

    public AgentTaskEntity task() { return task; }
    public ConversationMode mode() { return mode; }
    public ConversationMessageEntity systemMessage() { return systemMessage; }
    public ConversationMessageEntity userMessage() { return userMessage; }
    public ConversationMessageEntity assistantMessage() { return assistantMessage; }
    public boolean existingTask() { return existingTask; }
    public boolean titleGenerationNeeded() { return titleGenerationNeeded; }
}
