package com.aiagent.agent.problem.enums;

/**
 * Problem 当前排查阶段，等待用户由 ProblemStatus 表示。
 */
public enum ProblemStage {
    INIT,
    FIND_START_POINT,
    COLLECT_EVIDENCE,
    ANALYZE,
    FINISH
}
