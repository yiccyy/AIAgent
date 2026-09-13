package com.aiagent.eval.devops;

/** 单项规则检查结果。 */
public final class RuleCheck {

    private final String name;
    private final boolean passed;
    private final String detail;
    private final String category;

    public RuleCheck(String name, boolean passed, String detail, String category) {
        this.name = name;
        this.passed = passed;
        this.detail = detail;
        this.category = category;
    }

    public String getName() { return name; }
    public boolean isPassed() { return passed; }
    public String getDetail() { return detail; }
    public String getCategory() { return category; }
}
