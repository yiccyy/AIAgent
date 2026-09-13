package com.aiagent.eval.devops;

import java.util.List;

/** Python Judge 结果在 Java 侧的结构化模型。 */
public final class JudgeResult {

    private final String status;
    private final Double score;
    private final Boolean passed;
    private final List<String> strengths;
    private final List<String> issues;
    private final String evidenceAssessment;
    private final String reasoningSummary;
    private final String raw;

    public JudgeResult(String status, Double score, Boolean passed, List<String> strengths, List<String> issues,
        String evidenceAssessment, String reasoningSummary, String raw) {
        this.status = status;
        this.score = score;
        this.passed = passed;
        this.strengths = List.copyOf(strengths);
        this.issues = List.copyOf(issues);
        this.evidenceAssessment = evidenceAssessment;
        this.reasoningSummary = reasoningSummary;
        this.raw = raw;
    }

    public String getStatus() { return status; }
    public Double getScore() { return score; }
    public Boolean getPassed() { return passed; }
    public List<String> getStrengths() { return strengths; }
    public List<String> getIssues() { return issues; }
    public String getEvidenceAssessment() { return evidenceAssessment; }
    public String getReasoningSummary() { return reasoningSummary; }
    public String getRaw() { return raw; }

    public static JudgeResult skipped() {
        return new JudgeResult("skipped", null, null, List.of(), List.of("已跳过 Judge"), "", "", "");
    }

    public static JudgeResult failed(String detail) {
        return new JudgeResult("failed", null, null, List.of(), List.of(detail), "", "", "");
    }
}
