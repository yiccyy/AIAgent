package com.aiagent.agent.conversation.service;

import com.aiagent.agent.common.redis.AgentRedisKeys;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.properties.AppProperties.ConversationProperties;
import com.aiagent.agent.config.properties.ConversationCacheProperties;
import com.aiagent.agent.conversation.cache.ConversationCacheData;
import com.aiagent.agent.conversation.cache.ConversationCacheMessage;
import com.aiagent.agent.conversation.cache.RedisContextCache;
import com.aiagent.agent.conversation.entity.ConversationEventEntity;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Redis 会话缓存服务，缓存不可用时可以从 MySQL 重新生成。
 *
 * Redis 中的会话短期记忆拆分为两个结构：
 * 1、List（键 aiagent:conversation:{...}:messages ）：按会话顺序保存序列化后的消息对象，例如：
 *
 * {
 *   "messageId": 101,
 *   "sequenceNo": 8,
 *   "role": "USER",
 *   "content": "接口响应变慢了",
 *   "includedInContext": true
 * }
 *
 * 2、Hash（键 aiagent:conversation:{...}:metadata）：保存会话元数据，例如：
 * user_message_count       用户消息数量
 * last_sequence            缓存覆盖到的最后消息序号
 * generation                本次更新的唯一标识
 * summary                   会话摘要
 * tool_summary              工具结果压缩摘要
 * last_summarized_sequence  摘要覆盖到的消息序号
 *
 * List 负责有序消息读取，Hash 负责元数据的独立更新；两者都只是可重建缓存，
 * MySQL 才是会话持久化来源。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationCacheService {

    private final Clock clock;

    private static final DefaultRedisScript<Long> UPDATE_SUMMARY_SCRIPT =
        RedisContextCache.script("summary", Long.class);
    private ConversationCacheProperties limits = new ConversationCacheProperties();

    /** Redis 容量配置只在启动时绑定，两条上下文恢复路径共用同一保护。 */
    @Autowired
    public void configureCacheLimits(ConversationCacheProperties limits) {
        this.limits = limits;
    }

    /** 创建有界读写入口，沿用已有消息数和缓存保留时间配置。 */
    private RedisContextCache store() {
        return new RedisContextCache(redisTemplate, limits, properties.getMaxCachedMessages(),
            properties.getCacheRetention());
    }

    /** 两个正式键保持原名，并且处于同一个 Redis Cluster 槽。 */
    private List<String> keys(UserRequestContext userContext, String conversationId) {
        return List.of(redisKeys.conversationMetadataKey(userContext, conversationId),
            redisKeys.conversationMessagesKey(userContext, conversationId));
    }

    private final StringRedisTemplate redisTemplate;
    private final AgentRedisKeys redisKeys;
    private final ConversationProperties properties;
    private final ObjectMapper objectMapper;

    /**
     * 读取最近会话上下文，为 Agent 快速构建本轮模型输入提供缓存数据。
     *
     * 执行步骤：1、校验容量并分批读取消息；2、确认摘要和消息属于同一版本；
     * 3、定位最近 N 轮；4、读取两类摘要；5、异常时返回空数据，由 MySQL 提供完整历史。
     */
    public Mono<ConversationCacheData> loadRecentMessagesReactive(UserRequestContext userContext,
        String conversationId) {
        return Mono.fromCallable(() -> loadRecentMessages(userContext, conversationId));
    }

    /**
     * 读取最近会话内容，供上下文构建主线直接得到普通对象。
     *
     * 读取结果由两部分组成：List 中按顺序读取的消息，以及 Hash 中的会话元数据；
     * 后续由 {@code buildCacheData} 组合成“最近消息 + 摘要”。
     */
    public ConversationCacheData loadRecentMessages(UserRequestContext userContext, String conversationId) {
        try {
            return store().load(keys(userContext, conversationId))
                .map(snapshot -> buildCacheData(snapshot.getEntries(), snapshot.getHeader()))
                .orElseGet(ConversationCacheData::empty);
        } catch (RuntimeException exception) {
            return useEmptyDataAfterRedisFailure(conversationId, exception);
        }
    }

    /**
     * 追加已经提交的会话消息，避免失效缓存被后续追加误恢复。
     *
     * 执行步骤：1. 按顺序序列化消息；2. 检查容量并通过 Lua 原子追加；
     * 3. role=user 时增加轮次；4. 同时刷新 List 和 Hash 的七天 TTL。
     */
    public Mono<Void> appendMessagesReactive(UserRequestContext userContext, String conversationId,
        List<ConversationCacheMessage> messages) {
        return Mono.fromRunnable(() -> appendMessages(userContext, conversationId, messages));
    }

    /** 追加会话缓存，消息顺序仍由原子脚本和串行追加保证。 */
    public void appendMessages(UserRequestContext userContext, String conversationId,
        List<ConversationCacheMessage> messages) {
        try {
            for (ConversationCacheMessage message : messages) {
                appendMessage(userContext, conversationId, message);
            }
        } catch (RuntimeException exception) {
            markCacheInvalid(userContext, conversationId);
            ignoreCacheWriteFailureReactive(conversationId, exception);
        }
    }

    /** 知识答疑事件进入旧缓存；问题事件由问题缓存独立保存，避免重复占用内存。 */
    public void appendEvents(UserRequestContext userContext, String conversationId,
        List<ConversationEventEntity> events) {
        if (events == null || events.isEmpty()) {
            return;
        }
        List<ConversationCacheMessage> messages = events.stream().filter(event -> event.getProblemId() == null)
            .map(ConversationCacheMessage::from).toList();
        appendMessages(userContext, conversationId, messages);
    }

    /** 1、更新摘要与覆盖边界；2、刷新元数据 TTL。 */
    public Mono<Void> updateSummaryReactive(UserRequestContext userContext, String conversationId,
        String summary, long lastSummarizedSequence) {
        return Mono.fromRunnable(() -> updateSummary(userContext, conversationId,
            summary, lastSummarizedSequence));
    }

    /** 同时更新文本摘要和工具摘要，两个摘要共用同一摘要边界。 */
    public Mono<Void> updateSummaryReactive(UserRequestContext userContext, String conversationId,
        String summary, String toolSummary, long lastSummarizedSequence) {
        return Mono.fromRunnable(() -> updateSummary(userContext, conversationId, summary, toolSummary,
            lastSummarizedSequence));
    }

    /** 更新摘要缓存；摘要写入失败不会回滚已经提交的数据库结果。 */
    public void updateSummary(UserRequestContext userContext, String conversationId,
        String summary, long lastSummarizedSequence) {
        updateSummary(userContext, conversationId, summary, "", lastSummarizedSequence);
    }

    /** 更新 Redis Hash 中的两个摘要，文本摘要为空时保留已有工具摘要。 */
    public void updateSummary(UserRequestContext userContext, String conversationId,
        String summary, String toolSummary, long lastSummarizedSequence) {
        String text = summary == null ? "" : summary;
        String tools = toolSummary == null ? "" : toolSummary;
        long size = (long) RedisContextCache.bytes(text) + RedisContextCache.bytes(tools) + 1024;
        boolean fits = size <= limits.getMaxBytes();
        List<String> arguments = List.of(fits ? text : "", fits ? tools : "", Long.toString(lastSummarizedSequence),
            Long.toString(properties.getCacheRetention().toSeconds()), UUID.randomUUID().toString(),
            Integer.toString(limits.getMaxBytes()), fits ? "1" : "0");
        try {
            redisTemplate.execute(UPDATE_SUMMARY_SCRIPT, keys(userContext, conversationId), arguments.toArray());
        } catch (RuntimeException exception) {
            markCacheInvalid(userContext, conversationId);
            ignoreCacheWriteFailureReactive(conversationId, exception);
        }
    }

    /** 重建兼容入口沿用同一条有界流程。 */
    public Mono<Void> rebuildCacheReactive(UserRequestContext userContext, String conversationId,
        List<ConversationCacheMessage> messages, String summary, long lastSummarizedSequence) {
        return rebuildCacheReactive(userContext, conversationId, messages, summary, "", lastSummarizedSequence);
    }

    /** 分批暂存后一次发布，任何失败均保留数据库作为完整来源。 */
    public Mono<Void> rebuildCacheReactive(UserRequestContext userContext, String conversationId,
        List<ConversationCacheMessage> messages, String summary, String toolSummary, long lastSummarizedSequence) {
        return Mono.fromRunnable(() -> rebuildCache(userContext, conversationId, messages, summary,
            toolSummary, lastSummarizedSequence));
    }

    /** 同步重建兼容入口，与响应式入口共用容量检查。 */
    public void rebuildCache(UserRequestContext userContext, String conversationId,
        List<ConversationCacheMessage> messages, String summary, long lastSummarizedSequence) {
        rebuildCache(userContext, conversationId, messages, summary, "", lastSummarizedSequence);
    }

    /** 1、去掉已被摘要覆盖的旧消息；2、完整缓存剩余消息；3、超限明确失效，不能静默裁剪。 */
    public void rebuildCache(UserRequestContext userContext, String conversationId,
        List<ConversationCacheMessage> messages, String summary, String toolSummary, long lastSummarizedSequence) {
        boolean hasSummary = summary != null && !summary.isBlank();
        List<ConversationCacheMessage> retained = hasSummary
            ? messages.stream().filter(message -> message.sequenceNo() > lastSummarizedSequence).toList() : messages;
        Map<String, String> header = new LinkedHashMap<>();
        header.put("version", Long.toString(lastSummarizedSequence));
        header.put("last_sequence", Long.toString(messages.stream()
            .mapToLong(ConversationCacheMessage::sequenceNo).max().orElse(0)));
        header.put("user_message_count", Long.toString(messages.stream().filter(m -> "USER".equals(m.role())).count()));
        header.put("last_summarized_sequence", Long.toString(lastSummarizedSequence));
        header.put("summary", summary == null ? "" : summary);
        header.put("tool_summary", toolSummary == null ? "" : toolSummary);
        store().replace(keys(userContext, conversationId), header, retained, this::writeMessage);
    }

    /** 1、删除会话缓存；2、保留 MySQL 中的完整历史。 */
    public Mono<Void> clearCacheReactive(UserRequestContext userContext, String conversationId) {
        return Mono.fromRunnable(() -> clearCache(userContext, conversationId));
    }

    /** 清理会话缓存，数据库软删除与缓存清理保持先后顺序。 */
    public void clearCache(UserRequestContext userContext, String conversationId) {
        try {
            store().invalidate(keys(userContext, conversationId));
        } catch (RuntimeException exception) {
            ignoreCacheWriteFailureReactive(conversationId, exception);
        }
    }

    /** 1、序列化单条消息；2、通过同槽 Lua 更新 List、Hash 和 TTL。 */
    private void appendMessage(UserRequestContext userContext, String conversationId,
        ConversationCacheMessage message) {
        if (message.sequenceNo() == 1) {
            rebuildCache(userContext, conversationId, List.of(), "", 0);
        }
        store().append(keys(userContext, conversationId), message.sequenceNo(), writeMessage(message),
            "USER".equals(message.role()));
    }

    /**
     * 把 Redis 数据转换为模型可用的会话短期记忆。
     *
     * 组合规则：1、从 List 尾部截取最近 {@code recentMessageRounds} 个用户轮次；
     * 2、从 Hash 读取 {@code summary} 和 {@code tool_summary}；3、返回最近轮次与两类摘要。
     * 这里的轮次是用户消息轮次，不是 List 的物理元素条数。
     */
    private ConversationCacheData buildCacheData(List<String> jsonMessages, Map<String, String> metadata) {
        List<ConversationCacheMessage> parsed = jsonMessages.stream().map(this::readMessage).toList();
        List<ConversationCacheMessage> recent = selectRecentRounds(parsed, properties.getRecentMessageRounds());
        long userMessageCount = parseLong(metadata.get("user_message_count"));
        long summaryUntil = parseLong(metadata.get("last_summarized_sequence"));
        boolean cacheValid = "1".equals(metadata.get("valid"));
        return new ConversationCacheData(recent, userMessageCount, emptyToNull(metadata.get("summary")),
            emptyToNull(metadata.get("tool_summary")), summaryUntil, cacheValid);
    }

    /** 空摘要不代表历史已覆盖，避免上层把空串误判为有效摘要。 */
    private String emptyToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /** 标记缓存不可直接使用，下一次读取将回源 MySQL 重建。 */
    private void markCacheInvalid(UserRequestContext userContext, String conversationId) {
        try {
            store().invalidate(keys(userContext, conversationId));
        } catch (RuntimeException ignored) {
            // Redis 已经不可用，保留原异常日志即可；MySQL 仍是权威来源。
        }
    }

    /** 1、从尾部统计用户消息；2、截取最近 N 轮及其助手消息。 */
    private List<ConversationCacheMessage> selectRecentRounds(
        List<ConversationCacheMessage> messages, int maximumRounds) {
        int userMessages = 0;
        int recentStart = 0;
        for (int index = messages.size() - 1; index >= 0; index--) {
            ConversationCacheMessage message = messages.get(index);
            if ("USER".equals(message.role())) {
                if (++userMessages > maximumRounds) {
                    break;
                }
                // 按 USER 定位轮起点，避免把上一轮助手消息错误带入最近轮次。
                recentStart = index;
            }
        }
        return List.copyOf(messages.subList(recentStart, messages.size()));
    }

    /** 1、把消息转换为 JSON；2、序列化失败视为服务内部错误。 */
    private String writeMessage(ConversationCacheMessage message) {
        try {
            return objectMapper.writeValueAsString(message);
        } catch (JacksonException exception) {
            throw new IllegalStateException("会话缓存消息序列化失败", exception);
        }
    }

    /** 1、解析缓存消息；2、缓存损坏时改为读取 MySQL，不静默跳过消息。 */
    private ConversationCacheMessage readMessage(String json) {
        try {
            return objectMapper.readValue(json, ConversationCacheMessage.class);
        } catch (JacksonException exception) {
            throw new IllegalStateException("会话缓存消息解析失败", exception);
        }
    }

    /** 1、安全解析 Hash 数字；2、缺失字段按零处理。 */
    private long parseLong(String value) {
        return value == null || value.isBlank() ? 0 : Long.parseLong(value);
    }

    /** 记录缓存读取异常并返回空数据，让上下文构建流程改读 MySQL。 */
    private ConversationCacheData useEmptyDataAfterRedisFailure(String conversationId,
        Throwable exception) {
        log.warn("读取会话缓存失败，将改为读取 MySQL，conversationId={}", conversationId, exception);
        return ConversationCacheData.empty();
    }

    /** 1、记录缓存写入异常；2、不回滚已经提交的 MySQL 数据。 */
    private Mono<Void> ignoreCacheWriteFailureReactive(String conversationId, Throwable exception) {
        log.warn("写入会话缓存失败，后续将从 MySQL 重新生成，conversationId={}",
            conversationId, exception);
        return Mono.empty();
    }
}
