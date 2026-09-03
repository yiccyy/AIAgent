package com.aiagent.agent.problem.service;

import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.conversation.repository.ConversationMapper;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * 以数据库中的最终原因状态作为唯一结论门禁，避免任务恢复后依赖旧进程内存状态。
 */
@Service
@RequiredArgsConstructor
public class FinalReasonGateService {

    private final ConversationMapper conversationMapper;
    private final DatabaseOperationExecutor databaseOperationExecutor;

    /** 查询数据库中的最终原因状态，决定排障任务是否允许正常提交最终回答。 */
    public Mono<Boolean> hasAcceptedFinalReason(String taskId) {
        return databaseOperationExecutor.execute(() -> conversationMapper.hasAcceptedFinalReason(taskId));
    }

    /** 同步查询最终原因门禁，供普通 Agent 主循环判断是否允许结束任务。 */
    public boolean hasAcceptedFinalReasonSync(String taskId) {
        return databaseOperationExecutor.executeSync(() -> conversationMapper.hasAcceptedFinalReason(taskId));
    }
}
