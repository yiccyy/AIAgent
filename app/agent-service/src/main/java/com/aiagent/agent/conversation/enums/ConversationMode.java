package com.aiagent.agent.conversation.enums;

/**
 * 会话模式，创建后不允许由模型自行切换。
 */
public enum ConversationMode {

    /** 只使用知识库回答问题。 */
    KNOWLEDGE,

    /** 使用线上只读工具进行问题排查。 */
    PROBLEM
}
