package com.aiagent.agent.task.entity;

import java.time.Instant;
import lombok.Data;

/**
 * 任务最终回答中的结构化断言。
 */
@Data
public class AnswerClaimEntity {

    private Long id;
    private String taskId;
    private String problemId;
    private int claimNo;
    private String claimType;
    private String claimText;
    private Instant createdAt;
}
