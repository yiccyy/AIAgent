package com.aiagent.agent.task.model;

import java.util.List;
import lombok.Getter;

/**
 * 最终回答中的一条可校验断言。
 */
@Getter
public final class AnswerClaim {

    private final int claimNo;
    private final String type;
    private final String text;
    private final List<Long> evidenceIds;
    private final List<AnswerEvidence> evidences;

    /** 1、保存断言顺序和类型；2、复制证据 ID，避免后续修改绕过校验。 */
    public AnswerClaim(int claimNo, String type, String text, List<Long> evidenceIds) {
        this(claimNo, type, text, evidenceIds, List.of());
    }

    /** 保存已经通过 Harness 校验的证据摘要，供回答事件和断线恢复共同使用。 */
    public AnswerClaim(int claimNo, String type, String text, List<Long> evidenceIds,
        List<AnswerEvidence> evidences) {
        this.claimNo = claimNo;
        this.type = type;
        this.text = text;
        this.evidenceIds = evidenceIds == null ? List.of() : List.copyOf(evidenceIds);
        this.evidences = evidences == null ? List.of() : List.copyOf(evidences);
    }

    public int claimNo() {
        return claimNo;
    }

    public String type() {
        return type;
    }

    public String text() {
        return text;
    }

    public List<Long> evidenceIds() {
        return evidenceIds;
    }

    public List<AnswerEvidence> evidences() {
        return evidences;
    }

    /** 将证据摘要绑定到已校验断言，保持断言本身不可变。 */
    public AnswerClaim withEvidences(List<AnswerEvidence> evidenceItems) {
        return new AnswerClaim(claimNo, type, text, evidenceIds, evidenceItems);
    }
}
