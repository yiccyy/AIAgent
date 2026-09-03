package com.aiagent.agent.tool.model;

/**
 * 模型可见的工具结果状态，只表达模型下一步决策真正需要知道的执行事实。
 */
public enum ToolResultStatus {

    SUCCESS,
    SUCCESS_NO_DATA,
    REJECTED,
    FAILED,
    UNKNOWN
}
