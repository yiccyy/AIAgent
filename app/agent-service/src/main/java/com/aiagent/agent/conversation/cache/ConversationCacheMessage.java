package com.aiagent.agent.conversation.cache;

import com.aiagent.agent.conversation.entity.ConversationMessageEntity;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.EqualsAndHashCode;
import lombok.ToString;
/**
 * Redis 中缓存的会话消息。
 */
@EqualsAndHashCode
@ToString
public final class ConversationCacheMessage {

    private final Long messageId;
    private final long sequenceNo;
    private final String taskId;
    /** 缓存消息的问题归属，用于问题级上下文隔离。 */
    private final String problemId;
    private final Long previousMessageId;
    private final String role;
    private final String status;
    private final String content;
    private final boolean includedInContext;

    @JsonCreator
    public ConversationCacheMessage(@JsonProperty("messageId") Long messageId,
        @JsonProperty("sequenceNo") long sequenceNo, @JsonProperty("taskId") String taskId,
        @JsonProperty("problemId") String problemId,
        @JsonProperty("previousMessageId") Long previousMessageId, @JsonProperty("role") String role,
        @JsonProperty("status") String status, @JsonProperty("content") String content,
        @JsonProperty("includedInContext") boolean includedInContext) {
        this.messageId = messageId;
        this.sequenceNo = sequenceNo;
        this.taskId = taskId;
        this.problemId = problemId;
        this.previousMessageId = previousMessageId;
        this.role = role;
        this.status = status;
        this.content = content;
        this.includedInContext = includedInContext;
    }

    /** 兼容旧缓存构造方式；旧数据没有问题归属，只允许知识答疑路径继续读取。 */
    public ConversationCacheMessage(Long messageId, long sequenceNo, String taskId, Long previousMessageId,
        String role, String status, String content, boolean includedInContext) {
        this(messageId, sequenceNo, taskId, null, previousMessageId, role, status, content, includedInContext);
    }

    /** 1、读取 MySQL 消息；2、转换为 Redis 缓存消息。 */
    public static ConversationCacheMessage from(ConversationMessageEntity entity) {
        return new ConversationCacheMessage(entity.getId(), entity.getSequenceNo(), entity.getTaskId(),
            entity.getProblemId(),
            entity.getPreviousMessageId(), entity.getRole(), entity.getStatus(), entity.getContent(),
            entity.isIncludedInContext());
    }

    @JsonProperty("messageId") public Long messageId() { return messageId; }
    @JsonProperty("sequenceNo") public long sequenceNo() { return sequenceNo; }
    @JsonProperty("taskId") public String taskId() { return taskId; }
    @JsonProperty("problemId") public String problemId() { return problemId; }
    @JsonProperty("previousMessageId") public Long previousMessageId() { return previousMessageId; }
    @JsonProperty("role") public String role() { return role; }
    @JsonProperty("status") public String status() { return status; }
    @JsonProperty("content") public String content() { return content; }
    @JsonProperty("includedInContext") public boolean includedInContext() { return includedInContext; }
}
