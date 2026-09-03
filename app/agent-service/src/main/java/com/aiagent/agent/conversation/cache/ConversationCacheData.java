package com.aiagent.agent.conversation.cache;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import lombok.EqualsAndHashCode;
import lombok.ToString;

/**
 * Redis 中缓存的最近消息、用户消息数量和摘要。
 */
@EqualsAndHashCode
@ToString
public final class ConversationCacheData {

    private final List<ConversationCacheMessage> messages;
    private final long userMessageCount;
    private final String summary;
    private final long lastSummarizedSequence;

    /** 1、拒绝可变或空消息集合；2、保存不可变缓存数据。 */
    @JsonCreator
    public ConversationCacheData(@JsonProperty("messages") List<ConversationCacheMessage> messages,
        @JsonProperty("userMessageCount") long userMessageCount, @JsonProperty("summary") String summary,
        @JsonProperty("lastSummarizedSequence") long lastSummarizedSequence) {
        this.messages = messages == null ? List.of() : List.copyOf(messages);
        this.userMessageCount = userMessageCount;
        this.summary = summary;
        this.lastSummarizedSequence = lastSummarizedSequence;
    }

    /** 1、构造空缓存数据；2、让调用方改为读取 MySQL。 */
    public static ConversationCacheData empty() {
        return new ConversationCacheData(List.of(), 0, null, 0);
    }

    @JsonProperty("messages") public List<ConversationCacheMessage> messages() { return messages; }
    @JsonProperty("userMessageCount") public long userMessageCount() { return userMessageCount; }
    @JsonProperty("summary") public String summary() { return summary; }
    @JsonProperty("lastSummarizedSequence") public long lastSummarizedSequence() {
        return lastSummarizedSequence;
    }
}
