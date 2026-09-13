package com.aiagent.eval.devops;

/**
 * 程序根据执行状态和规则结果生成的确定性归因摘要。
 *
 * <p>这里的“问题归属”表示评测事实所属的处理层，不猜测模型内部原因；
 * 只有规则和执行记录能够直接证明的内容才会进入“已确认”结论。</p>
 */
public final class FailureAttribution {

    private final String conclusionStatus;
    private final String problemType;
    private final String ownership;
    private final String firstDeviation;
    private final String evidence;

    public FailureAttribution(String conclusionStatus, String problemType, String ownership,
        String firstDeviation, String evidence) {
        this.conclusionStatus = conclusionStatus;
        this.problemType = problemType;
        this.ownership = ownership;
        this.firstDeviation = firstDeviation;
        this.evidence = evidence;
    }

    public String getConclusionStatus() { return conclusionStatus; }
    public String getProblemType() { return problemType; }
    public String getOwnership() { return ownership; }
    public String getFirstDeviation() { return firstDeviation; }
    public String getEvidence() { return evidence; }
}
