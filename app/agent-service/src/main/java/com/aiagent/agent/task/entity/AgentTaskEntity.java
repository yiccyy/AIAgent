package com.aiagent.agent.task.entity;

import java.time.LocalDateTime;
import lombok.Data;

/**
 * MySQL Agent 任务记录。
 */
@Data
public class AgentTaskEntity {

    private String id;
    private String conversationId;
    private String problemId;
    private String tenantId;
    private String userId;
    private Long userMessageId;
    private Long assistantMessageId;
    private String idempotencyKey;
    private String status;
    private String outcome;
    private String currentStage;
    private String checkpoint;
    private String systemPromptHash;
    private String systemPromptContent;
    private int modelRequestCount;
    private boolean cancelRequested;
    private String errorCode;
    private String errorMessage;
    /** 任务最终结论的可信程度。 */
    private String confidence;
    /** 任务最终输出中的下一步建议。 */
    private String nextStep;
    /** 任务最终输出中尚未确认的内容 JSON。 */
    private String unconfirmedItems;
    private String queryTimezone;
    private LocalDateTime queryStartAt;
    private LocalDateTime queryEndAt;
    private String currentExecutorId;
    private long executionVersion;
    private LocalDateTime executionDeadlineAt;
    private String stopReason;
    private long nextEventSequence;
    private LocalDateTime heartbeatDeadlineAt;
    private LocalDateTime startedAt;
    private LocalDateTime completedAt;
    private LocalDateTime updatedAt;
}
