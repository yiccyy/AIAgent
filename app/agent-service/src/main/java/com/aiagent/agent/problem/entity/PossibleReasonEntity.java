package com.aiagent.agent.problem.entity;

import com.aiagent.agent.problem.enums.FinalReasonRole;
import com.aiagent.agent.problem.enums.PossibleReasonStatus;

import java.time.LocalDateTime;
import lombok.Data;

/**
 * 可能原因及其验证生命周期记录。
 */
@Data
public class PossibleReasonEntity {

    private Long id;
    private String taskId;
    private String problemId;
    private String reason;
    private String whyPossible;
    private String supportConditions;
    private String excludeConditions;
    private PossibleReasonStatus status;
    private FinalReasonRole finalRole;
    private Integer finalRank;
    private int createdRound;
    private int version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
