package com.aiagent.agent.conversation.cache;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import lombok.EqualsAndHashCode;
import lombok.ToString;

/**
 * Redis 中缓存的最近消息、用户消息数量、文本摘要和工具摘要。
 */
@EqualsAndHashCode
@ToString
public final class ConversationCacheData {

    private final List<ConversationCacheMessage> messages;
    private final long userMessageCount;
    private final String summary;
    private final String toolSummary;
    private final long lastSummarizedSequence;
    private final boolean cacheValid;

    /** 1、拒绝可变或空消息集合；2、保存不可变缓存数据。 */
    @JsonCreator
    public ConversationCacheData(@JsonProperty("messages") List<ConversationCacheMessage> messages,
        @JsonProperty("userMessageCount") long userMessageCount, @JsonProperty("summary") String summary,
        @JsonProperty("toolSummary") String toolSummary,
        @JsonProperty("lastSummarizedSequence") long lastSummarizedSequence,
        @JsonProperty("cacheValid") Boolean cacheValid) {
        this.messages = messages == null ? List.of() : List.copyOf(messages);
        this.userMessageCount = userMessageCount;
        this.summary = summary;
        this.toolSummary = toolSummary;
        this.lastSummarizedSequence = lastSummarizedSequence;
        this.cacheValid = cacheValid == null || cacheValid;
    }

    /** 兼容旧测试和旧缓存对象，未记录失效标记时按可用处理。 */
    public ConversationCacheData(List<ConversationCacheMessage> messages, long userMessageCount,
        String summary, long lastSummarizedSequence) {
        this(messages, userMessageCount, summary, null, lastSummarizedSequence, true);
    }

    /** 兼容调用方显式传入工具摘要的构造方式。 */
    public ConversationCacheData(List<ConversationCacheMessage> messages, long userMessageCount,
        String summary, String toolSummary, long lastSummarizedSequence) {
        this(messages, userMessageCount, summary, toolSummary, lastSummarizedSequence, true);
    }

    /** 兼容旧缓存数据构造方式，未提供工具摘要时按空值处理。 */
    public ConversationCacheData(List<ConversationCacheMessage> messages, long userMessageCount,
        String summary, long lastSummarizedSequence, Boolean cacheValid) {
        this(messages, userMessageCount, summary, null, lastSummarizedSequence, cacheValid);
    }

    /** 1、构造空缓存数据；2、让调用方改为读取 MySQL。 */
    public static ConversationCacheData empty() {
        return new ConversationCacheData(List.of(), 0, null, null, 0, false);
    }

    @JsonProperty("messages") public List<ConversationCacheMessage> messages() { return messages; }
    @JsonProperty("userMessageCount") public long userMessageCount() { return userMessageCount; }
    @JsonProperty("summary") public String summary() { return summary; }
    @JsonProperty("toolSummary") public String toolSummary() { return toolSummary; }
    @JsonProperty("lastSummarizedSequence") public long lastSummarizedSequence() {
        return lastSummarizedSequence;
    }
    @JsonProperty("cacheValid") public boolean cacheValid() { return cacheValid; }
}
