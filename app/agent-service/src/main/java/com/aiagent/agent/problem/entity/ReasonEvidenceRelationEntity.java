package com.aiagent.agent.problem.entity;

import com.aiagent.agent.problem.enums.EvidenceRelationType;

import java.time.LocalDateTime;
import lombok.Data;

/**
 * 记录可能原因与证据之间的当前语义关系。
 */
@Data
public class ReasonEvidenceRelationEntity {

    private Long id;
    private String taskId;
    private String problemId;
    private Long reasonId;
    private Long evidenceId;
    private EvidenceRelationType relationType;
    private String relationReason;
    private int modelRound;
    private int version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
