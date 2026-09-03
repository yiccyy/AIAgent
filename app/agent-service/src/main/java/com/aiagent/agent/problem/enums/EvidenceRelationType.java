package com.aiagent.agent.problem.enums;

/**
 * 证据与可能原因之间的语义关系。
 */
public enum EvidenceRelationType {

    /** 证据支持该可能原因。 */
    SUPPORT,

    /** 证据明确反驳该可能原因。 */
    EXCLUDE,

    /** 当前证据不足以判断关系。 */
    UNCLEAR
}
