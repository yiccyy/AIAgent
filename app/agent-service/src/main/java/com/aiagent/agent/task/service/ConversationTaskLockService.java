package com.aiagent.agent.task.service;

import com.aiagent.agent.config.properties.AppProperties.AgentTaskProperties;
import com.aiagent.agent.common.redis.AgentRedisKeys;
import com.aiagent.agent.common.user.UserRequestContext;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

/**
 * 控制同一会话只能执行一个排障任务。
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

    private final StringRedisTemplate redisTemplate;
    private final AgentRedisKeys redisKeys;
    private final AgentTaskProperties taskProperties;

    /** 申请会话任务锁并设置自动失效时间；任务创建只短暂占用 Redis 锁。 */
    public boolean tryLockConversation(UserRequestContext userContext, String conversationId,
        String lockToken) {
        Boolean locked = redisTemplate.opsForValue().setIfAbsent(
            redisKeys.conversationTaskLockKey(userContext, conversationId), lockToken,
            taskProperties.getHeartbeatTimeout());
        return Boolean.TRUE.equals(locked);
    }

    /** 1、确认锁仍属于当前任务；2、延长锁的自动失效时间。 */
    public boolean refreshTaskLock(UserRequestContext userContext, String conversationId,
        String lockToken) {
        List<String> keys = List.of(redisKeys.conversationTaskLockKey(userContext, conversationId));
        List<String> arguments = List.of(lockToken, Long.toString(taskProperties.getHeartbeatTimeout().toSeconds()));
        Long result = redisTemplate.execute(COMPARE_EXPIRE_SCRIPT, keys, arguments.toArray());
        return Long.valueOf(1L).equals(result);
    }

    /** 1、确认锁仍属于当前任务；2、防止旧任务删除新任务的锁。 */
    public void releaseTaskLock(UserRequestContext userContext, String conversationId, String lockToken) {
        redisTemplate.execute(COMPARE_DELETE_SCRIPT,
            List.of(redisKeys.conversationTaskLockKey(userContext, conversationId)),
            List.of(lockToken).toArray());
    }
}
