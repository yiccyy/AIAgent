package com.aiagent.agent.conversation.enums;

/** 会话标题来源，用于保护用户标题不被异步模型结果覆盖。 */
public enum ConversationTitleSource {
    DEFAULT,
    FALLBACK,
    MODEL,
    USER
}
