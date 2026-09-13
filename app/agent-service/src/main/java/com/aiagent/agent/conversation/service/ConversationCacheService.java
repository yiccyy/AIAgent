package com.aiagent.agent.conversation.service;

import com.aiagent.agent.config.properties.AppProperties.ConversationProperties;
import com.aiagent.agent.common.redis.AgentRedisKeys;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.conversation.cache.ConversationCacheData;
import com.aiagent.agent.conversation.cache.ConversationCacheMessage;
import com.aiagent.agent.conversation.entity.ConversationEventEntity;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
 * last_cached_sequence     缓存覆盖到的最后消息序号
 * last_updated              最近更新时间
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

    private static final DefaultRedisScript<Long> APPEND_SCRIPT = new DefaultRedisScript<>("""
        local currentSequence = redis.call('HGET', KEYS[2], 'last_cached_sequence')
        if currentSequence and tonumber(currentSequence) >= tonumber(ARGV[4]) then
            return redis.call('LLEN', KEYS[1])
        end
        redis.call('RPUSH', KEYS[1], ARGV[1])
        redis.call('HINCRBY', KEYS[2], 'user_message_count', ARGV[2])
        redis.call('HSET', KEYS[2], 'last_updated', ARGV[3])
        redis.call('HSET', KEYS[2], 'cache_valid', 'true')
        local lastSequence = redis.call('HGET', KEYS[2], 'last_cached_sequence')
        if not lastSequence or tonumber(lastSequence) < tonumber(ARGV[4]) then
            redis.call('HSET', KEYS[2], 'last_cached_sequence', ARGV[4])
        end
        redis.call('EXPIRE', KEYS[1], ARGV[5])
        redis.call('EXPIRE', KEYS[2], ARGV[5])
        return redis.call('LLEN', KEYS[1])
        """, Long.class);

    private static final DefaultRedisScript<Long> REBUILD_SCRIPT = new DefaultRedisScript<>("""
        local currentSequence = redis.call('HGET', KEYS[2], 'last_cached_sequence')
        if currentSequence and tonumber(currentSequence) > tonumber(ARGV[3]) then
            return 0
        end
        local currentSummarySequence = redis.call('HGET', KEYS[2], 'last_summarized_sequence')
        local currentSummary = redis.call('HGET', KEYS[2], 'summary')
        local currentToolSummary = redis.call('HGET', KEYS[2], 'tool_summary')
        local keepCurrentSummary = currentSummarySequence
            and tonumber(currentSummarySequence) > tonumber(ARGV[2])
        redis.call('DEL', KEYS[1], KEYS[2])
        for index = 8, #ARGV do
            redis.call('RPUSH', KEYS[1], ARGV[index])
        end
        redis.call('HSET', KEYS[2], 'user_message_count', ARGV[1],
            'last_cached_sequence', ARGV[3], 'last_updated', ARGV[5], 'cache_valid', 'true')
        if keepCurrentSummary then
            redis.call('HSET', KEYS[2], 'summary', currentSummary,
                'tool_summary', currentToolSummary or '', 'last_summarized_sequence', currentSummarySequence)
        elseif ARGV[6] ~= '' or ARGV[7] ~= '' then
            redis.call('HSET', KEYS[2], 'summary', ARGV[6],
                'tool_summary', ARGV[7], 'last_summarized_sequence', ARGV[2])
        end
        redis.call('EXPIRE', KEYS[1], ARGV[4])
        redis.call('EXPIRE', KEYS[2], ARGV[4])
        return 1
        """, Long.class);

    private static final DefaultRedisScript<Long> UPDATE_SUMMARY_SCRIPT = new DefaultRedisScript<>("""
        local currentSequence = redis.call('HGET', KEYS[1], 'last_summarized_sequence')
        if currentSequence and tonumber(currentSequence) > tonumber(ARGV[3]) then
            return 0
        end
        if currentSequence and tonumber(currentSequence) == tonumber(ARGV[3]) and ARGV[2] == '' then
            return 0
        end
        local currentToolSummary = redis.call('HGET', KEYS[1], 'tool_summary')
        local toolSummary = ARGV[2] == '' and (currentToolSummary or '') or ARGV[2]
        redis.call('HSET', KEYS[1], 'summary', ARGV[1], 'tool_summary', toolSummary,
            'last_summarized_sequence', ARGV[3], 'last_updated', ARGV[4])
        redis.call('EXPIRE', KEYS[1], ARGV[5])
        return 1
        """, Long.class);

    private final StringRedisTemplate redisTemplate;
    private final AgentRedisKeys redisKeys;
    private final ConversationProperties properties;
    private final ObjectMapper objectMapper;

    /**
     * 读取最近会话上下文，为 Agent 快速构建本轮模型输入提供缓存数据。
     *
     * 执行步骤：1、从缓存尾部读取有限数量的消息；2、读取会话摘要信息；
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
        String messagesKey = redisKeys.conversationMessagesKey(userContext, conversationId);
        String metadataKey = redisKeys.conversationMetadataKey(userContext, conversationId);
        try {
            List<String> messages = loadRecentMessageJson(messagesKey);
            Map<String, String> metadata = new java.util.HashMap<>();
            redisTemplate.opsForHash().entries(metadataKey).forEach((key, value) ->
                metadata.put(String.valueOf(key), String.valueOf(value)));
            return buildCacheData(messages, metadata);
        } catch (RuntimeException exception) {
            return useEmptyDataAfterRedisFailure(conversationId, exception);
        }
    }

    /** 1、从 List 尾部按批读取；2、找到足够的 user 轮边界后停止，避免整表读取。 */
    private List<String> loadRecentMessageJson(String messagesKey) {
        int batchSize = properties.getMaxCachedMessages();
        List<String> olderMessages = new ArrayList<>();
        int userCount = 0;
        long end = -1;
        while (true) {
            long start = end - batchSize + 1;
            List<String> batch = redisTemplate.opsForList().range(messagesKey, start, end);
            if (batch == null || batch.isEmpty()) {
                return List.copyOf(olderMessages);
            }
            List<String> combined = new ArrayList<>(batch.size() + olderMessages.size());
            combined.addAll(batch);
            combined.addAll(olderMessages);
            userCount += countUserMessages(batch);
            if (batch.size() < batchSize || userCount > properties.getRecentMessageRounds()) {
                return List.copyOf(combined);
            }
            olderMessages = combined;
            end = start - 1;
        }
    }

    /** 1、解析当前批次角色；2、统计 user 轮边界。 */
    private int countUserMessages(List<String> messages) {
        return (int) messages.stream().map(this::readMessage)
            .filter(message -> "USER".equals(message.role())).count();
    }

    /**
     * 原子重建会话缓存，避免并发请求看到半套消息或摘要元数据。
     *
     * 执行步骤：1. 按顺序序列化消息；2. 逐条通过 Lua 原子追加；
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

    /** 将 MySQL 已提交的事件追加到 Redis List，事件缓存失败不影响权威事件。 */
    public void appendEvents(UserRequestContext userContext, String conversationId,
        List<ConversationEventEntity> events) {
        if (events == null || events.isEmpty()) {
            return;
        }
        List<ConversationCacheMessage> messages = events.stream().map(ConversationCacheMessage::from).toList();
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
        String key = redisKeys.conversationMetadataKey(userContext, conversationId);
        List<String> arguments = List.of(summary == null ? "" : summary, toolSummary == null ? "" : toolSummary,
            Long.toString(lastSummarizedSequence), clock.instant().toString(),
            Long.toString(properties.getCacheRetention().toSeconds()));
        try {
            redisTemplate.execute(UPDATE_SUMMARY_SCRIPT, List.of(key), arguments.toArray());
        } catch (RuntimeException exception) {
            markCacheInvalid(userContext, conversationId);
            ignoreCacheWriteFailureReactive(conversationId, exception);
        }
    }

    /**
     * 重建步骤：1、删除不完整缓存；2、从 MySQL 按顺序重新写入消息；
     * 3、恢复摘要信息。
     */
    public Mono<Void> rebuildCacheReactive(UserRequestContext userContext, String conversationId,
        List<ConversationCacheMessage> messages, String summary, long lastSummarizedSequence) {
        String messagesKey = redisKeys.conversationMessagesKey(userContext, conversationId);
        String metadataKey = redisKeys.conversationMetadataKey(userContext, conversationId);
        List<String> arguments = buildRebuildArguments(messages, summary, "", lastSummarizedSequence);
        return Mono.fromRunnable(() -> redisTemplate.execute(REBUILD_SCRIPT,
            List.of(messagesKey, metadataKey), arguments.toArray()));
    }

    /** 重建缓存时同时恢复数据库中的工具摘要。 */
    public Mono<Void> rebuildCacheReactive(UserRequestContext userContext, String conversationId,
        List<ConversationCacheMessage> messages, String summary, String toolSummary, long lastSummarizedSequence) {
        String messagesKey = redisKeys.conversationMessagesKey(userContext, conversationId);
        String metadataKey = redisKeys.conversationMetadataKey(userContext, conversationId);
        List<String> arguments = buildRebuildArguments(messages, summary, toolSummary, lastSummarizedSequence);
        return Mono.fromRunnable(() -> redisTemplate.execute(REBUILD_SCRIPT,
            List.of(messagesKey, metadataKey), arguments.toArray()));
    }

    /** 原子重建缓存，供上下文构建流程使用。 */
    public void rebuildCache(UserRequestContext userContext, String conversationId,
        List<ConversationCacheMessage> messages, String summary, long lastSummarizedSequence) {
        String messagesKey = redisKeys.conversationMessagesKey(userContext, conversationId);
        String metadataKey = redisKeys.conversationMetadataKey(userContext, conversationId);
        List<String> arguments = buildRebuildArguments(messages, summary, "", lastSummarizedSequence);
        redisTemplate.execute(REBUILD_SCRIPT, List.of(messagesKey, metadataKey), arguments.toArray());
    }

    /** 同步重建缓存时同时恢复工具摘要，供非响应式兼容入口使用。 */
    public void rebuildCache(UserRequestContext userContext, String conversationId,
        List<ConversationCacheMessage> messages, String summary, String toolSummary, long lastSummarizedSequence) {
        String messagesKey = redisKeys.conversationMessagesKey(userContext, conversationId);
        String metadataKey = redisKeys.conversationMetadataKey(userContext, conversationId);
        List<String> arguments = buildRebuildArguments(messages, summary, toolSummary, lastSummarizedSequence);
        redisTemplate.execute(REBUILD_SCRIPT, List.of(messagesKey, metadataKey), arguments.toArray());
    }

    /** 1、删除会话缓存；2、保留 MySQL 中的完整历史。 */
    public Mono<Void> clearCacheReactive(UserRequestContext userContext, String conversationId) {
        return Mono.fromRunnable(() -> clearCache(userContext, conversationId));
    }

    /** 清理会话缓存，数据库软删除与缓存清理保持先后顺序。 */
    public void clearCache(UserRequestContext userContext, String conversationId) {
        try {
            redisTemplate.delete(List.of(redisKeys.conversationMessagesKey(userContext, conversationId),
                redisKeys.conversationMetadataKey(userContext, conversationId)));
        } catch (RuntimeException exception) {
            ignoreCacheWriteFailureReactive(conversationId, exception);
        }
    }

    /** 1、序列化单条消息；2、通过同槽 Lua 更新 List、Hash 和 TTL。 */
    private void appendMessage(UserRequestContext userContext, String conversationId,
        ConversationCacheMessage message) {
        String json = writeMessage(message);
        String userMessageIncrement = "USER".equals(message.role()) ? "1" : "0";
        List<String> keys = List.of(redisKeys.conversationMessagesKey(userContext, conversationId),
            redisKeys.conversationMetadataKey(userContext, conversationId));
        List<String> arguments = List.of(json, userMessageIncrement, clock.instant().toString(),
            Long.toString(message.sequenceNo()), Long.toString(properties.getCacheRetention().toSeconds()));
        redisTemplate.execute(APPEND_SCRIPT, keys, arguments.toArray());
    }

    /** 组装缓存重建脚本参数，保证普通入口和兼容入口使用完全相同的数据顺序。 */
    private List<String> buildRebuildArguments(List<ConversationCacheMessage> messages,
        String summary, long lastSummarizedSequence) {
        return buildRebuildArguments(messages, summary, "", lastSummarizedSequence);
    }

    /** 组装包含工具摘要的缓存重建参数，保证两个摘要在同一 Lua 脚本中恢复。 */
    private List<String> buildRebuildArguments(List<ConversationCacheMessage> messages,
        String summary, String toolSummary, long lastSummarizedSequence) {
        List<String> serializedMessages = messages.stream().map(this::writeMessage).toList();
        long userMessageCount = messages.stream().filter(message -> "USER".equals(message.role())).count();
        long lastCachedSequence = messages.stream().mapToLong(ConversationCacheMessage::sequenceNo).max().orElse(0);
        List<String> arguments = new ArrayList<>();
        arguments.add(Long.toString(userMessageCount));
        arguments.add(Long.toString(lastSummarizedSequence));
        arguments.add(Long.toString(lastCachedSequence));
        arguments.add(Long.toString(properties.getCacheRetention().toSeconds()));
        arguments.add(clock.instant().toString());
        arguments.add(summary == null ? "" : summary);
        arguments.add(toolSummary == null ? "" : toolSummary);
        arguments.addAll(serializedMessages);
        return arguments;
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
        String validValue = metadata.get("cache_valid");
        boolean cacheValid = validValue == null || Boolean.parseBoolean(validValue);
        return new ConversationCacheData(recent, userMessageCount, metadata.get("summary"),
            metadata.get("tool_summary"), summaryUntil, cacheValid);
    }

    /** 标记缓存不可直接使用，下一次读取将回源 MySQL 重建。 */
    private void markCacheInvalid(UserRequestContext userContext, String conversationId) {
        try {
            redisTemplate.opsForHash().put(redisKeys.conversationMetadataKey(userContext, conversationId),
                "cache_valid", "false");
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

    /** 1、记录缓存读取异常；2、返回空数据，让调用方改读 MySQL。 */
    private Mono<ConversationCacheData> useEmptyDataAfterRedisFailureReactive(String conversationId,
        Throwable exception) {
        log.warn("读取会话缓存失败，将改为读取 MySQL，conversationId={}", conversationId, exception);
        return Mono.just(ConversationCacheData.empty());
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
