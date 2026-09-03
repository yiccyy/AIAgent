package com.aiagent.agent.problem.enums;

/**
 * 可能原因的生命周期状态。
 */
public enum PossibleReasonStatus {

    /** 模型刚刚提出的假设，尚未开始验证。 */
    PROPOSED,

    /** 已经存在待验证证据，等待继续判断。 */
    VERIFYING,

    /** 已有证据支持该假设。 */
    SUPPORTED,

    /** 已有明确反证，可以排除该假设。 */
    EXCLUDED,

    /** 同一假设同时存在支持和反对证据。 */
    CONFLICTED,

    /** 该假设已被选为当前最终原因候选。 */
    FINAL_CANDIDATE

}
