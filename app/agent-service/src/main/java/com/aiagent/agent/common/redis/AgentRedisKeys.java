package com.aiagent.agent.common.redis;

import com.aiagent.agent.common.user.UserRequestContext;

import org.springframework.stereotype.Component;

/**
 * 统一生成 Redis Cluster 使用的会话和任务数据键。
 */
@Component
public class AgentRedisKeys {

    private static final String PREFIX = "aiagent";

    /** 1、把租户、用户和会话放入同一数据分区；2、生成会话消息键。 */
    public String conversationMessagesKey(UserRequestContext userContext, String conversationId) {
        return conversationKeyPrefix(userContext, conversationId) + ":messages";
    }

    /** 1、复用相同数据分区；2、生成会话附加信息键。 */
    public String conversationMetadataKey(UserRequestContext userContext, String conversationId) {
        return conversationKeyPrefix(userContext, conversationId) + ":metadata";
    }

    /** 1、复用会话数据分区；2、生成会话任务锁。 */
    public String conversationTaskLockKey(UserRequestContext userContext, String conversationId) {
        return conversationKeyPrefix(userContext, conversationId) + ":task-lock";
    }

    /** 1、按任务 ID 分区；2、生成取消通知键。 */
    public String taskCancellationKey(String taskId) {
        return PREFIX + ":task:{" + taskId + "}:cancellation";
    }

    /** 1、按任务 ID 分区；2、生成短期 SSE 事件键。 */
    public String taskEventsKey(String taskId) {
        return PREFIX + ":task:{" + taskId + "}:events";
    }

    /** 1、构造 Redis 数据分区标识；2、保证会话数据和任务锁可以原子更新。 */
    private String conversationKeyPrefix(UserRequestContext userContext, String conversationId) {
        String dataPartition = userContext.tenantId() + ":" + userContext.userId() + ":" + conversationId;
        return PREFIX + ":conversation:{" + dataPartition + "}";
    }
}
