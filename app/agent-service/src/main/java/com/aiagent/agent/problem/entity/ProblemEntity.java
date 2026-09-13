package com.aiagent.agent.problem.entity;

import java.time.Instant;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 持续问题记录，保存跨多个 Task 的排查状态。
 */
@Data
public class ProblemEntity {

    private String id;
    private String conversationId;
    private String tenantId;
    private String userId;
    private String title;
    private String status;
    private String currentStage;
    private String timezone;
    private LocalDateTime eventStartAt;
    private LocalDateTime eventEndAt;
    private String problemSummary;
    private String nextStep;
    private String conclusion;
    private String confidence;
    private String waitingType;
    private String waitingData;
    private String waitingTaskId;
    private Long waitingProblemVersion;
    private long version;
    private Instant createdAt;
    private Instant updatedAt;
    private Instant closedAt;
}
