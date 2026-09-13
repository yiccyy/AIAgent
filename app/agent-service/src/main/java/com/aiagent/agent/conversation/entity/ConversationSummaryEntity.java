package com.aiagent.agent.conversation.entity;

import java.time.Instant;
import lombok.Data;

/**
 * MySQL 会话摘要记录。
 */
@Data
public class ConversationSummaryEntity {

    private Long id;
    private String conversationId;
    private String content;
    /** 工具结果经过上下文压缩后的摘要，和用户/助手文本摘要分开维护。 */
    private String toolSummary;
    private long lastSummarizedSequence;
    private int summarizedMessageCount;
    private Instant createdAt;
}
