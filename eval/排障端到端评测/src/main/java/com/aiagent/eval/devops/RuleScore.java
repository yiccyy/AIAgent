package com.aiagent.eval.devops;

import java.util.List;

/** 一条 Case 的规则总分和硬门禁结果。 */
public final class RuleScore {

    private final double score;
    private final boolean passed;
    private final List<RuleCheck> checks;
    private final List<String> issues;
    private final List<String> failureCategories;

    public RuleScore(double score, boolean passed, List<RuleCheck> checks, List<String> issues,
        List<String> failureCategories) {
        this.score = score;
        this.passed = passed;
        this.checks = List.copyOf(checks);
        this.issues = List.copyOf(issues);
        this.failureCategories = List.copyOf(failureCategories);
    }

    public double getScore() { return score; }
    public boolean isPassed() { return passed; }
    public List<RuleCheck> getChecks() { return checks; }
    public List<String> getIssues() { return issues; }
    public List<String> getFailureCategories() { return failureCategories; }
}
