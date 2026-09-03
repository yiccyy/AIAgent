package com.aiagent.agent.task.service;

import com.aiagent.agent.config.properties.AppProperties.AgentTaskProperties;
import com.aiagent.agent.common.redis.AgentRedisKeys;
import com.aiagent.agent.common.user.UserRequestContext;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * 控制同一会话只能执行一个后台排障任务。
 */
@Service
@RequiredArgsConstructor
public class ConversationTaskLockService {

    private static final DefaultRedisScript<Long> COMPARE_EXPIRE_SCRIPT = new DefaultRedisScript<>("""
        if redis.call('GET', KEYS[1]) == ARGV[1] then
            return redis.call('EXPIRE', KEYS[1], ARGV[2])
        end
        return 0
        """, Long.class);

    private static final DefaultRedisScript<Long> COMPARE_DELETE_SCRIPT = new DefaultRedisScript<>("""
        if redis.call('GET', KEYS[1]) == ARGV[1] then
            return redis.call('DEL', KEYS[1])
        end
        return 0
        """, Long.class);

    private final ReactiveStringRedisTemplate redisTemplate;
    private final AgentRedisKeys redisKeys;
    private final AgentTaskProperties taskProperties;

    /** 1、尝试获取会话执行锁；2、设置自动失效时间，避免异常退出后永久占用。 */
    public Mono<Boolean> tryLockConversation(UserRequestContext userContext, String conversationId,
        String lockToken) {
        return redisTemplate.opsForValue().setIfAbsent(
            redisKeys.conversationTaskLockKey(userContext, conversationId), lockToken,
            taskProperties.getHeartbeatTimeout());
    }

    /** 1、确认锁仍属于当前任务；2、延长锁的自动失效时间。 */
    public Mono<Boolean> refreshTaskLock(UserRequestContext userContext, String conversationId,
        String lockToken) {
        List<String> keys = List.of(redisKeys.conversationTaskLockKey(userContext, conversationId));
        List<String> arguments = List.of(lockToken,
            Long.toString(taskProperties.getHeartbeatTimeout().toSeconds()));
        return redisTemplate.execute(COMPARE_EXPIRE_SCRIPT, keys, arguments)
            .next().map(result -> result == 1L).defaultIfEmpty(false);
    }

    /** 1、确认锁仍属于当前任务；2、防止旧任务删除新任务的锁。 */
    public Mono<Void> releaseTaskLock(UserRequestContext userContext, String conversationId,
        String lockToken) {
        return redisTemplate.execute(COMPARE_DELETE_SCRIPT,
            List.of(redisKeys.conversationTaskLockKey(userContext, conversationId)),
            List.of(lockToken)).then();
    }
}
