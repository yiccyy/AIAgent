package com.aiagent.agent.task.service;

import com.aiagent.agent.config.properties.AppProperties.AgentTaskProperties;
import com.aiagent.agent.common.redis.AgentRedisKeys;

import java.time.Duration;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 在多个服务实例之间传递任务取消通知。
 */
@Service
@RequiredArgsConstructor
public class TaskCancellationService {

    private static final Duration CANCELLATION_CHECK_INTERVAL = Duration.ofMillis(250);

    private final ReactiveStringRedisTemplate redisTemplate;
    private final AgentRedisKeys redisKeys;
    private final AgentTaskProperties taskProperties;

    /** 1、写入任务取消通知；2、按任务事件保留时间自动清理。 */
    public Mono<Void> sendCancellation(String taskId) {
        return redisTemplate.opsForValue().set(redisKeys.taskCancellationKey(taskId), "1",
            taskProperties.getEventRetention()).then();
    }

    /** 1、定期检查取消通知；2、收到通知后结束等待。 */
    public Mono<Void> waitForCancellation(String taskId) {
        return Flux.interval(CANCELLATION_CHECK_INTERVAL)
            .concatMap(ignored -> redisTemplate.hasKey(redisKeys.taskCancellationKey(taskId)))
            .filter(Boolean.TRUE::equals).next().then();
    }
}
