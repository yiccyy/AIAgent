package com.aiagent.agent.problem.enums;

/**
 * 可能原因在最终诊断中的角色。
 */
public enum FinalReasonRole {

    /** 最能解释当前问题的主要原因。 */
    MAIN,

    /** 对故障形成有影响，但不是主要原因的伴随原因。 */
    RELATED
}
