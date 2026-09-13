package com.aiagent.agent.conversation.enums;

/** 会话事件类型，覆盖模型协议和 Harness 工具交互。 */
public enum ConversationEventType {
    SYSTEM_MESSAGE,
    USER_MESSAGE,
    ASSISTANT_MESSAGE,
    TOOL_CALL,
    TOOL_RESULT
}
