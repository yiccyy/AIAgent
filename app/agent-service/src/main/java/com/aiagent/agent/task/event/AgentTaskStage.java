package com.aiagent.agent.task.event;

/**
 * 面向用户的 Agent 执行阶段，只表达可理解的进度，不暴露模型内部思维。
 */
public enum AgentTaskStage {

    /** 知识答疑的理解阶段。 */
    KNOWLEDGE_UNDERSTANDING("正在理解问题"),
    /** 知识答疑的检索阶段。 */
    KNOWLEDGE_RETRIEVING("正在检索知识"),
    /** 知识答疑的资料分析阶段。 */
    KNOWLEDGE_ANALYZING("正在分析资料"),
    /** 知识答疑的答案整理阶段。 */
    KNOWLEDGE_ORGANIZING("正在整理答案"),
    /** 知识答疑的回答生成阶段。 */
    KNOWLEDGE_GENERATING("正在生成回答"),
    /** 问题排查的现象分析阶段。 */
    PROBLEM_ANALYZING("正在分析现象"),
    /** 问题排查的入口定位阶段。 */
    PROBLEM_LOCATING_ENTRY("正在定位入口"),
    /** 问题排查的工具执行阶段。 */
    PROBLEM_EXECUTING_TOOL("正在执行排查工具"),
    /** 问题排查的结果验证阶段。 */
    PROBLEM_VALIDATING("正在验证排查结果"),
    /** 问题排查的结论生成阶段。 */
    PROBLEM_GENERATING_CONCLUSION("正在生成结论"),
    /** 问题排查的非最终结论回答阶段。 */
    PROBLEM_GENERATING_RESPONSE("正在生成回答");

    private final String displayText;

    AgentTaskStage(String displayText) {
        this.displayText = displayText;
    }

    /** 返回前端可直接展示的中文阶段文案。 */
    public String getDisplayText() {
        return displayText;
    }
}
