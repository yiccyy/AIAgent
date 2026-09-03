package com.aiagent.agent.task.entity;

import com.aiagent.agent.task.enums.AgentEventSource;
import com.aiagent.agent.task.enums.AgentEventTargetType;
import com.aiagent.agent.task.enums.AgentEventType;

import java.time.LocalDateTime;
import lombok.Data;

/**
 * Agent 运行事件记录，用于恢复、审计和执行过程复盘。
 */
@Data
public class AgentEventEntity {

    private Long id;
    private String taskId;
    private String problemId;
    private long eventSequence;
    private AgentEventType eventType;
    private AgentEventTargetType targetType;
    private Long targetId;
    private AgentEventSource eventSource;
    private String eventData;
    private String publishStatus;
    private int publishAttempts;
    private String publishExecutorId;
    private long publishVersion;
    private LocalDateTime publishDeadlineAt;
    private LocalDateTime nextPublishAt;
    private LocalDateTime publishedAt;
    private String lastPublishError;
    private LocalDateTime createdAt;
}
