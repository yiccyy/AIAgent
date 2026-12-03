package com.aiagent.agent.task.entity;

import java.time.Instant;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * MySQL Agent 任务记录。
 */
@Data
public class AgentTaskEntity {

    private String id;
    private String conversationId;
    /** 创建任务时已知的会话事件位置，只在内存传递，不新增任务表字段。 */
    private long contextEventSequence;
    private String problemId;
    private String tenantId;
    private String userId;
    private Long userMessageId;
    private Long assistantMessageId;
    private String idempotencyKey;
    /** 提交参数哈希，防止同一幂等键对应不同问题。 */
    private String requestHash;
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
    private Instant executionDeadlineAt;
    private String stopReason;
    private long nextEventSequence;
    private Instant heartbeatDeadlineAt;
    private Instant startedAt;
    private Instant completedAt;
    private Instant updatedAt;
}
