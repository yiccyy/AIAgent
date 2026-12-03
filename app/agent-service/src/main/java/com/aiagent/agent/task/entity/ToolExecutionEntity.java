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
    /** Agent 在工具调用前生成并持久化的下游幂等键。 */
    private String idempotencyKey;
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
    /** 工具执行前保存的原始模型批次与位置，实例退出后仍能恢复调用关系。 */
    private Integer batchNo;
    private Integer callIndex;
    /** 调度器提交到工作线程取出任务的真实等待毫秒，未入队时保持为空。 */
    private Long queueMs;
    private Instant createdAt;
    private Instant startedAt;
    private Instant completedAt;
    private Instant updatedAt;
}
