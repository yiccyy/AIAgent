package com.aiagent.agent.task.service;

import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.task.entity.AnswerClaimEntity;
import com.aiagent.agent.problem.service.EvidencePresentationService;
import com.aiagent.agent.task.model.AnswerClaim;
import com.aiagent.agent.task.model.AnswerEvidence;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * 读取任务最终回答的断言和证据关系，供断线恢复使用。
 */
@Service
@RequiredArgsConstructor
public class AnswerClaimQueryService {

    private final ConversationMapper conversationMapper;
    private final DatabaseOperationExecutor databaseOperationExecutor;
    private final EvidencePresentationService evidencePresentationService;

    /** 使用数据库专用线程池读取回答断言，避免阻塞任务事件 Reactor 线程。 */
    public Mono<List<AnswerClaim>> listReactive(String taskId, String problemId) {
        return databaseOperationExecutor.executeReactive(() -> conversationMapper.listAnswerClaims(taskId, problemId)
            .stream().map(entity -> toClaim(entity, problemId)).toList());
    }

    /** 组装断言和证据 ID，保持与最终回答落库时相同的顺序。 */
    private AnswerClaim toClaim(AnswerClaimEntity entity, String problemId) {
        List<Long> evidenceIds = conversationMapper.listAnswerClaimEvidenceIds(entity.getId(), problemId);
        List<AnswerEvidence> evidences = evidenceIds.stream()
            .map(evidenceId -> conversationMapper.findEvidenceInProblem(entity.getTaskId(), problemId, evidenceId))
            .filter(java.util.Objects::nonNull)
            .map(evidencePresentationService::toAnswerEvidence)
            .toList();
        return new AnswerClaim(entity.getClaimNo(), entity.getClaimType(), entity.getClaimText(), evidenceIds,
            evidences);
    }
}
