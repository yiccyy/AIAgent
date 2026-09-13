package com.aiagent.agent.conversation.model;

import com.aiagent.agent.conversation.entity.ConversationMessageEntity;

import java.util.List;
import lombok.EqualsAndHashCode;
import lombok.ToString;

/**
 * 摘要和最近完整消息组成的上下文结果。
 */
@EqualsAndHashCode
@ToString
public final class ConversationSummaryResult {

    private final String summary;
    private final String toolSummary;
    private final long lastSummarizedSequence;
    private final List<ConversationMessageEntity> recentMessages;

    /** 1、接收摘要和最近消息；2、复制为不可变消息列表。 */
    public ConversationSummaryResult(String summary, long lastSummarizedSequence,
        List<ConversationMessageEntity> recentMessages) {
        this(summary, null, lastSummarizedSequence, recentMessages);
    }

    /** 接收文本摘要、工具摘要和最近消息，保证两类摘要在上下文构建时同时返回。 */
    public ConversationSummaryResult(String summary, String toolSummary, long lastSummarizedSequence,
        List<ConversationMessageEntity> recentMessages) {
        this.summary = summary;
        this.toolSummary = toolSummary;
        this.lastSummarizedSequence = lastSummarizedSequence;
        this.recentMessages = List.copyOf(recentMessages);
    }

    public String summary() {
        return summary;
    }

    public String toolSummary() {
        return toolSummary;
    }

    public long lastSummarizedSequence() {
        return lastSummarizedSequence;
    }

    public List<ConversationMessageEntity> recentMessages() {
        return recentMessages;
    }
}
