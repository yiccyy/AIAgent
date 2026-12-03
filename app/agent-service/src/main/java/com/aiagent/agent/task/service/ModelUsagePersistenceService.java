package com.aiagent.agent.task.service;

import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.task.entity.ModelCallUsageEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/** 持久化模型调用用量，供无观测面板场景按任务复盘。 */
@Service
@RequiredArgsConstructor
public class ModelUsagePersistenceService {

    private final ConversationMapper conversationMapper;
    private final DatabaseOperationExecutor databaseOperationExecutor;
    /**
     * 1、把阻塞写入切到数据库专用线程池；2、按任务和模型轮次幂等写入；
     * 3、由调用方决定观测写入失败是否影响主流程。
     */
    public Mono<Void> saveReactive(ModelCallUsageEntity usage) {
        return databaseOperationExecutor.executeReactive(() -> {
            conversationMapper.upsertModelCallUsage(usage);
            // 完整新观测由模型适配器持有请求快照并独立收口，本服务只幂等保存旧用量表。
            return true;
        }).then();
    }
}
