package com.aiagent.agent.problem.entity;

import java.time.LocalDateTime;
import lombok.Data;

/**
 * Problem 涉及的服务或基础设施目标。
 */
@Data
public class ProblemTargetEntity {

    private Long id;
    private String problemId;
    private String targetType;
    private String targetId;
    private String role;
    private String status;
    private String reason;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
