package com.aiagent.agent.problem.entity;

import java.time.Instant;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 从真实工具结果中提取的结构化证据记录。
 */
@Data
public class EvidenceEntity {

    private Long id;
    private String taskId;
    private String problemId;
    private Long toolExecutionId;
    private String sourceType;
    private String resultPath;
    private String evidenceSummary;
    private LocalDateTime queryStartAt;
    private LocalDateTime queryEndAt;
    private LocalDateTime dataStartTime;
    private LocalDateTime dataEndTime;
    private String contentHash;
    private Instant createdAt;
}
