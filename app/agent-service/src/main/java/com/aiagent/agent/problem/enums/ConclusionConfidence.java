package com.aiagent.agent.problem.enums;

/**
 * 任务最终结论的可信程度。
 */
public enum ConclusionConfidence {

    /** 证据直接且完整地确认了结论。 */
    CONFIRMED,

    /** 多条相对独立证据支持结论，但仍保留少量边界。 */
    HIGH_CONFIDENCE,

    /** 只有部分或间接证据支持，仍需要继续验证。 */
    POSSIBLE,

    /** 当前证据不足以形成有效结论。 */
    UNKNOWN
}
