package com.aiagent.agent.conversation.service;

import com.aiagent.agent.config.properties.AppProperties.ConversationProperties;
import com.aiagent.agent.common.redis.AgentRedisKeys;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.conversation.cache.ConversationCacheData;
import com.aiagent.agent.conversation.cache.ConversationCacheMessage;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Redis 会话缓存服务，缓存不可用时可以从 MySQL 重新生成。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationCacheService {

    private static final DefaultRedisScript<Long> APPEND_SCRIPT = new DefaultRedisScript<>("""
        redis.call('RPUSH', KEYS[1], ARGV[1])
        redis.call('HINCRBY', KEYS[2], 'user_message_count', ARGV[2])
        redis.call('HSET', KEYS[2], 'last_updated', ARGV[3])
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
        local keepCurrentSummary = currentSummarySequence
            and tonumber(currentSummarySequence) > tonumber(ARGV[2])
        redis.call('DEL', KEYS[1], KEYS[2])
        for index = 7, #ARGV do
            redis.call('RPUSH', KEYS[1], ARGV[index])
        end
        redis.call('HSET', KEYS[2], 'user_message_count', ARGV[1],
            'last_cached_sequence', ARGV[3], 'last_updated', ARGV[5])
        if keepCurrentSummary then
            redis.call('HSET', KEYS[2], 'summary', currentSummary,
                'last_summarized_sequence', currentSummarySequence)
        elseif ARGV[6] ~= '' then
            redis.call('HSET', KEYS[2], 'summary', ARGV[6],
                'last_summarized_sequence', ARGV[2])
        end
        redis.call('EXPIRE', KEYS[1], ARGV[4])
        redis.call('EXPIRE', KEYS[2], ARGV[4])
        return 1
        """, Long.class);

    private static final DefaultRedisScript<Long> UPDATE_SUMMARY_SCRIPT = new DefaultRedisScript<>("""
        local currentSequence = redis.call('HGET', KEYS[1], 'last_summarized_sequence')
        if currentSequence and tonumber(currentSequence) >= tonumber(ARGV[2]) then
            return 0
        end
        redis.call('HSET', KEYS[1], 'summary', ARGV[1],
            'last_summarized_sequence', ARGV[2], 'last_updated', ARGV[3])
        redis.call('EXPIRE', KEYS[1], ARGV[4])
        return 1
        """, Long.class);

    private final ReactiveStringRedisTemplate redisTemplate;
    private final AgentRedisKeys redisKeys;
    private final ConversationProperties properties;
    private final ObjectMapper objectMapper;

    /**
     * 读取最近会话上下文，为 Agent 快速构建本轮模型输入提供缓存数据。
     *
     * 执行步骤：1、从缓存尾部读取有限数量的消息；2、读取会话附加信息；
     * 3、定位最近 N 轮；4、Redis 异常时返回空数据，由 MySQL 提供完整历史。
     */
    public Mono<ConversationCacheData> loadRecentMessages(UserRequestContext userContext,
        String conversationId) {
        String messagesKey = redisKeys.conversationMessagesKey(userContext, conversationId);
        String metadataKey = redisKeys.conversationMetadataKey(userContext, conversationId);
        // 两个起点：分别读取消息列表和会话元数据；
        // 转换：合并成一次模型上下文缓存结果。
        Mono<List<String>> messages = loadRecentMessageJson(messagesKey);
        Mono<Map<String, String>> metadata = redisTemplate.opsForHash()
            .entries(metadataKey).collectMap(entry -> String.valueOf(entry.getKey()),
                entry -> String.valueOf(entry.getValue()));
        Mono<ConversationCacheData> cacheData = Mono.zip(messages, metadata)
            .map(tuple -> buildCacheData(tuple.getT1(), tuple.getT2()));
        return cacheData.onErrorResume(exception -> useEmptyDataAfterRedisFailure(
            conversationId, exception));
    }

    /** 1、从 List 尾部按批读取；2、找到足够的 user 轮边界后停止，避免整表读取。 */
    private Mono<List<String>> loadRecentMessageJson(String messagesKey) {
        int batchSize = properties.getMaxCachedMessages();
        return loadMessageBatch(messagesKey, -batchSize, -1, new ArrayList<>(), 0);
    }

    /** 1、读取当前尾部批次；2、把更老批次前置；3、轮次足够或到达头部时结束。 */
    private Mono<List<String>> loadMessageBatch(String key, long start, long end,
        List<String> newerMessages, int userCount) {
        Flux<String> currentBatchSource = redisTemplate.opsForList().range(key, start, end);
        Mono<List<String>> currentBatch = currentBatchSource.collectList();
        return currentBatch.flatMap(batch -> mergeMessageBatch(
            key, start, newerMessages, userCount, batch));
    }

    /** 合并当前批次；不够最近轮次时直接结束，否则换源读取更老一批消息。 */
    private Mono<List<String>> mergeMessageBatch(String key, long start,
        List<String> newerMessages, int userCount, List<String> batch) {
        List<String> combined = new ArrayList<>(batch.size() + newerMessages.size());
        combined.addAll(batch);
        combined.addAll(newerMessages);
        int totalUsers = userCount + countUserMessages(batch);
        if (batch.size() < properties.getMaxCachedMessages()
            || totalUsers > properties.getRecentMessageRounds()) {
            return Mono.just(List.copyOf(combined));
        }
        long nextEnd = start - 1;
        long nextStart = nextEnd - properties.getMaxCachedMessages() + 1;
        return loadMessageBatch(key, nextStart, nextEnd, combined, totalUsers);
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
    public Mono<Void> appendMessages(UserRequestContext userContext, String conversationId,
        List<ConversationCacheMessage> messages) {
        // 起点：消息列表；按顺序换源：逐条写 Redis，防止消息顺序被并发打乱。
        Flux<Long> appendResults = Flux.fromIterable(messages)
            .concatMap(message -> appendMessage(userContext, conversationId, message));
        Mono<Void> appendCompleted = appendResults.then();
        return appendCompleted.onErrorResume(exception -> ignoreCacheWriteFailure(
            conversationId, exception));
    }

    /** 1、更新摘要与覆盖边界；2、刷新元数据 TTL。 */
    public Mono<Void> updateSummary(UserRequestContext userContext, String conversationId,
        String summary, long lastSummarizedSequence) {
        String key = redisKeys.conversationMetadataKey(userContext, conversationId);
        List<String> arguments = List.of(summary, Long.toString(lastSummarizedSequence),
            Instant.now().toString(), Long.toString(properties.getCacheRetention().toSeconds()));
        // 起点：执行 Lua 更新摘要；then：丢掉脚本返回值，只关心更新是否完成。
        Mono<Long> updateResult = redisTemplate.execute(UPDATE_SUMMARY_SCRIPT, List.of(key), arguments).next();
        return updateResult.then().onErrorResume(exception -> ignoreCacheWriteFailure(
            conversationId, exception));
    }

    /**
     * 重建步骤：1、删除不完整缓存；2、从 MySQL 按顺序重新写入消息；
     * 3、恢复摘要信息。
     */
    public Mono<Void> rebuildCache(UserRequestContext userContext, String conversationId,
        List<ConversationCacheMessage> messages, String summary, long lastSummarizedSequence) {
        String messagesKey = redisKeys.conversationMessagesKey(userContext, conversationId);
        String metadataKey = redisKeys.conversationMetadataKey(userContext, conversationId);
        List<String> serializedMessages = messages.stream().map(this::writeMessage).toList();
        long userMessageCount = messages.stream().filter(message -> "USER".equals(message.role())).count();
        long lastCachedSequence = messages.stream().mapToLong(ConversationCacheMessage::sequenceNo).max().orElse(0);
        List<String> arguments = new ArrayList<>();
        arguments.add(Long.toString(userMessageCount));
        arguments.add(Long.toString(lastSummarizedSequence));
        arguments.add(Long.toString(lastCachedSequence));
        arguments.add(Long.toString(properties.getCacheRetention().toSeconds()));
        arguments.add(Instant.now().toString());
        arguments.add(summary == null ? "" : summary);
        arguments.addAll(serializedMessages);
        // 起点：执行原子重建脚本；then：只把脚本完成信号交给上层。
        Mono<Long> rebuildResult = redisTemplate.execute(REBUILD_SCRIPT,
            List.of(messagesKey, metadataKey), arguments).next();
        return rebuildResult.then();
    }

    /** 1、删除会话缓存；2、保留 MySQL 中的完整历史。 */
    public Mono<Void> clearCache(UserRequestContext userContext, String conversationId) {
        Mono<Long> deleteResult = redisTemplate.delete(
            redisKeys.conversationMessagesKey(userContext, conversationId),
            redisKeys.conversationMetadataKey(userContext, conversationId));
        return deleteResult.then().onErrorResume(exception -> ignoreCacheWriteFailure(
            conversationId, exception));
    }

    /** 1、序列化单条消息；2、通过同槽 Lua 更新 List、Hash 和 TTL。 */
    private Mono<Long> appendMessage(UserRequestContext userContext, String conversationId,
        ConversationCacheMessage message) {
        String json = writeMessage(message);
        String userMessageIncrement = "USER".equals(message.role()) ? "1" : "0";
        List<String> keys = List.of(redisKeys.conversationMessagesKey(userContext, conversationId),
            redisKeys.conversationMetadataKey(userContext, conversationId));
        List<String> arguments = List.of(json, userMessageIncrement, Instant.now().toString(),
            Long.toString(message.sequenceNo()), Long.toString(properties.getCacheRetention().toSeconds()));
        // 起点：执行 Lua 原子追加；结果是 Redis 当前列表长度，供上层只用于完成控制。
        return redisTemplate.execute(APPEND_SCRIPT, keys, arguments).next();
    }

    /** 1、解析 JSON 消息；2、从尾部反扫 role=user；3、恢复正向顺序。 */
    private ConversationCacheData buildCacheData(List<String> jsonMessages, Map<String, String> metadata) {
        List<ConversationCacheMessage> parsed = jsonMessages.stream().map(this::readMessage).toList();
        List<ConversationCacheMessage> recent = selectRecentRounds(parsed, properties.getRecentMessageRounds());
        long userMessageCount = parseLong(metadata.get("user_message_count"));
        long summaryUntil = parseLong(metadata.get("last_summarized_sequence"));
        return new ConversationCacheData(recent, userMessageCount, metadata.get("summary"), summaryUntil);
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
    private Mono<ConversationCacheData> useEmptyDataAfterRedisFailure(String conversationId,
        Throwable exception) {
        log.warn("读取会话缓存失败，将改为读取 MySQL，conversationId={}", conversationId, exception);
        return Mono.just(ConversationCacheData.empty());
    }

    /** 1、记录缓存写入异常；2、不回滚已经提交的 MySQL 数据。 */
    private Mono<Void> ignoreCacheWriteFailure(String conversationId, Throwable exception) {
        log.warn("写入会话缓存失败，后续将从 MySQL 重新生成，conversationId={}",
            conversationId, exception);
        return Mono.empty();
    }
}
