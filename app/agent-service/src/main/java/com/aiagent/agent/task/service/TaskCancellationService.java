package com.aiagent.agent.task.service;

import com.aiagent.agent.config.properties.AppProperties.AgentTaskProperties;
import com.aiagent.agent.common.redis.AgentRedisKeys;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * 在多个服务实例之间传递任务取消通知。
 */
@Service
@RequiredArgsConstructor
public class TaskCancellationService {

    private final StringRedisTemplate redisTemplate;
    private final AgentRedisKeys redisKeys;
    private final AgentTaskProperties taskProperties;

    /** 写入取消通知并按事件保留时间清理；调用方应先记录数据库取消请求。 */
    public void sendCancellation(String taskId) {
        redisTemplate.opsForValue().set(redisKeys.taskCancellationKey(taskId), "1",
            taskProperties.getEventRetention());
    }

    /** 读取一次取消通知，主循环在模型轮次和工具批次边界检查。 */
    public boolean isCancellationRequested(String taskId) {
        return Boolean.TRUE.equals(redisTemplate.hasKey(redisKeys.taskCancellationKey(taskId)));
    }
}
