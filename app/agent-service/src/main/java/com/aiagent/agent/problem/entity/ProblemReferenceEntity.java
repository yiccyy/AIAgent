package com.aiagent.agent.problem.entity;

import java.time.LocalDateTime;
import lombok.Data;

/**
 * Problem 使用的知识文档引用，不作为线上 Evidence。
 */
@Data
public class ProblemReferenceEntity {

    private Long id;
    private String problemId;
    private String documentId;
    private String referenceType;
    private String reason;
    private LocalDateTime createdAt;
}
