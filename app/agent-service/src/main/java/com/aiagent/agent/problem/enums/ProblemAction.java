package com.aiagent.agent.problem.enums;

/**
 * 用户对当前 Problem 的操作。
 */
public enum ProblemAction {

    /** 默认沿用会话当前 Problem。 */
    CONTINUE,

    /** 用户明确要求创建新的 Problem。 */
    NEW
}
