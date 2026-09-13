package com.aiagent.agent.task.entity;

import java.time.Instant;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * MySQL 工具执行记录。
 */
@Data
public class ToolExecutionEntity {

    private Long id;
    private String taskId;
    private String problemId;
    private String toolCallId;
    private String toolName;
    private String requestedSchemaHash;
    private String actualSchemaHash;
    private String argumentsJson;
    private String argumentsHash;
    private String resultSentToModel;
    private String resultPath;
    private String resultHash;
    private Long resultSize;
    private Instant resultExpiresAt;
    private String queryTimezone;
    private LocalDateTime queryStartAt;
    private LocalDateTime queryEndAt;
    private String status;
    private String errorType;
    private String errorMessage;
    private int attempts;
    private Long durationMs;
    private Instant createdAt;
    private Instant startedAt;
    private Instant completedAt;
    private Instant updatedAt;
}
