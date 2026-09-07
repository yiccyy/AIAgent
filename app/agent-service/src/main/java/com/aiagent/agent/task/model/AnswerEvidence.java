package com.aiagent.agent.task.model;

import lombok.Getter;

/**
 * 最终回答中面向用户展示的证据摘要。
 *
 * <p>证据编号仍由 {@link AnswerClaim} 保留，用于审计和数据库关系；
 * 这里单独提供来源、时间和关键字段，避免用户只能看到无法理解的内部主键。
 * </p>
 */
@Getter
public final class AnswerEvidence {

    private final Long evidenceId;
    private final String sourceLabel;
    private final String observedAt;
    private final String summary;

    /** 复制展示字段，避免证据摘要在回答生成后被外部修改。 */
    public AnswerEvidence(Long evidenceId, String sourceLabel, String observedAt, String summary) {
        this.evidenceId = evidenceId;
        this.sourceLabel = sourceLabel;
        this.observedAt = observedAt;
        this.summary = summary;
    }

    public Long evidenceId() {
        return evidenceId;
    }

    public String sourceLabel() {
        return sourceLabel;
    }

    public String observedAt() {
        return observedAt;
    }

    public String summary() {
        return summary;
    }
}
