package com.aiagent.agent.conversation.service;

import com.aiagent.agent.common.redis.AgentRedisKeys;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.properties.AppProperties.ConversationProperties;
import com.aiagent.agent.config.properties.ConversationCacheProperties;
import com.aiagent.agent.conversation.cache.ProblemContextData;
import com.aiagent.agent.conversation.cache.RedisContextCache;
import com.aiagent.agent.conversation.entity.ConversationEventEntity;
import com.aiagent.agent.conversation.entity.ProblemContextEntity;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** Redis 保存问题压缩历史和完整新增事件，缓存不完整时明确回源 MySQL。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProblemContextCacheService {
    private final StringRedisTemplate redisTemplate;
    private final AgentRedisKeys redisKeys;
    private final ConversationProperties properties;
    private final ObjectMapper objectMapper;

    private ConversationCacheProperties limits = new ConversationCacheProperties();

    /** 注入启动时固定的 Redis 容量配置。 */
    @Autowired
    public void configureCacheLimits(ConversationCacheProperties limits) {
        this.limits = limits;
    }

    /** 两组缓存共享同样的分页、容量和并发保护。 */
    private RedisContextCache store() {
        return new RedisContextCache(redisTemplate, limits, properties.getMaxCachedMessages(),
            properties.getCacheRetention());
    }

    /** 读取完整缓存；缺失、过期、损坏和位置不匹配都交由数据库恢复。 */
    public Optional<ProblemContextData> load(UserRequestContext user, String conversationId,
        String problemId, long untilSequence) {
        if (untilSequence <= 0) {
            return Optional.empty();
        }
        try {
            Optional<RedisContextCache.Snapshot> cached = store().load(keys(user, conversationId, problemId));
            if (cached.isEmpty()) {
                return Optional.empty();
            }
            RedisContextCache.Snapshot snapshot = cached.get();
            if (!Long.toString(untilSequence).equals(snapshot.getHeader().get("last_sequence"))) {
                return Optional.empty();
            }
            ProblemContextEntity context = objectMapper.readValue(snapshot.getHeader().get("context"),
                ProblemContextEntity.class);
            List<ConversationEventEntity> events = new ArrayList<>();
            for (String value : snapshot.getEntries()) {
                events.add(objectMapper.readValue(value, ConversationEventEntity.class));
            }
            return Optional.of(new ProblemContextData(context, events, untilSequence));
        } catch (RuntimeException exception) {
            log.warn("问题上下文缓存读取失败，将从数据库恢复，problemId={}", problemId, exception);
            return Optional.empty();
        }
    }

    /** 原子替换压缩历史和新增事件，复用现有短期记忆保留时间。 */
    public void replace(UserRequestContext user, ProblemContextData data) {
        ProblemContextEntity context = data.getContext();
        try {
            Map<String, String> header = Map.of("context", objectMapper.writeValueAsString(context),
                "version", Long.toString(context.getVersion()), "last_sequence", Long.toString(data.getLastSequence()));
            store().replace(keys(user, context.getConversationId(), context.getProblemId()), header,
                data.getEvents(), objectMapper::writeValueAsString);
        } catch (RuntimeException exception) {
            log.warn("问题上下文缓存更新失败，数据库结果已保留，problemId={}", context.getProblemId(), exception);
            invalidate(user, context.getConversationId(), context.getProblemId());
        }
    }

    /** 已提交事件按原始顺序追加；不在此处生成摘要，也不创建不完整的新缓存。 */
    public void append(UserRequestContext user, List<ConversationEventEntity> events) {
        if (user == null) {
            return;
        }
        for (ConversationEventEntity event : events) {
            if (event.getProblemId() == null) {
                continue;
            }
            try {
                store().append(keys(user, event.getConversationId(), event.getProblemId()),
                    event.getSequenceNo(), objectMapper.writeValueAsString(event), false);
            } catch (RuntimeException exception) {
                log.warn("问题新增事件缓存写入失败，problemId={}", event.getProblemId(), exception);
                invalidate(user, event.getConversationId(), event.getProblemId());
            }
        }
    }

    /** 删除失效缓存；即使 Redis 故障导致删除失败，读取位置校验仍能发现漏写事件。 */
    public void invalidate(UserRequestContext user, String conversationId, String problemId) {
        try {
            store().invalidate(keys(user, conversationId, problemId));
        } catch (RuntimeException exception) {
            log.warn("问题上下文缓存清理失败，problemId={}", problemId, exception);
        }
    }

    /** 问题缓存沿用会话分区，两个键位于同一 Redis Cluster 槽。 */
    private List<String> keys(UserRequestContext user, String conversationId, String problemId) {
        String key = redisKeys.conversationMetadataKey(user, conversationId) + ":problem:" + problemId;
        return List.of(key + ":context", key + ":events");
    }
}
