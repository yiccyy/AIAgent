package com.aiagent.agent.task.service;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.problem.entity.EvidenceEntity;
import com.aiagent.agent.task.api.EvaluationTraceResponse;
import com.aiagent.agent.task.api.EvaluationTraceResponse.EvaluationAnswerClaim;
import com.aiagent.agent.task.api.EvaluationTraceResponse.EvaluationEvidence;
import com.aiagent.agent.task.api.EvaluationTraceResponse.EvaluationModelCall;
import com.aiagent.agent.task.api.EvaluationTraceResponse.EvaluationToolCall;
import com.aiagent.agent.task.entity.AnswerClaimEntity;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.entity.ModelCallUsageEntity;
import com.aiagent.agent.task.entity.ToolExecutionEntity;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 查询本地评测所需的完整任务执行追踪。 */
@Service
@RequiredArgsConstructor
public class EvaluationTraceQueryService {

    private final ConversationMapper conversationMapper;
    private final DatabaseOperationExecutor databaseOperationExecutor;

    /**
     * 查询任务追踪。
     *
     * <p>执行步骤：1、校验租户和用户归属；2、读取工具、证据和断言；
     * 3、按数据库主键恢复证据关系。为什么由服务统一组装：
     * 评测需要看到原始回填结果，但普通时间线必须继续保持脱敏。</p>
     */
    public EvaluationTraceResponse getTrace(UserRequestContext userContext, String taskId) {
        return databaseOperationExecutor.execute(() -> {
            AgentTaskEntity task = conversationMapper.findTask(taskId, userContext.tenantId(), userContext.userId());
            if (task == null) {
                throw AgentException.notFound("任务不存在");
            }
            List<ToolExecutionEntity> tools = conversationMapper.listToolExecutions(taskId);
            List<ModelCallUsageEntity> modelCalls = conversationMapper.listModelCallUsages(taskId);
            List<EvidenceEntity> evidences = conversationMapper.listEvidence(taskId);
            List<AnswerClaimEntity> claims = conversationMapper.listAnswerClaims(taskId, task.getProblemId());
            return new EvaluationTraceResponse(task.getId(), task.getStatus(), task.getOutcome(),
                findFinalAnswer(task), task.getErrorCode(), task.getErrorMessage(),
                modelCalls.stream().map(this::toModelCall).toList(),
                tools.stream().map(this::toToolCall).toList(),
                evidences.stream().map(this::toEvidence).toList(), claims.stream()
                    .map(claim -> toAnswerClaim(claim, task.getProblemId())).toList());
        });
    }

    /** 最终回答正文保存在助手消息中，任务表只保存结构化结论字段。 */
    private String findFinalAnswer(AgentTaskEntity task) {
        if (task.getAssistantMessageId() == null) {
            return "";
        }
        var message = conversationMapper.findMessage(task.getConversationId(), task.getAssistantMessageId());
        return message == null ? "" : message.getContent();
    }

    private EvaluationToolCall toToolCall(ToolExecutionEntity tool) {
        return new EvaluationToolCall(tool.getId(), tool.getToolCallId(), tool.getToolName(),
            tool.getArgumentsJson(), tool.getResultSentToModel(), tool.getStatus(), tool.getErrorType(),
            tool.getErrorMessage(), tool.getAttempts(), tool.getDurationMs());
    }

    /** 把持久化用量转换为只读评测模型，缺失 Token 保持为空而不是误报为零。 */
    private EvaluationModelCall toModelCall(ModelCallUsageEntity usage) {
        return new EvaluationModelCall(usage.getModelRequestNumber(), usage.getUsageSource(),
            usage.getPromptTokens(), usage.getCompletionTokens(), usage.getTotalTokens(),
            usage.getFirstTokenDurationMs(), usage.getDurationMs(), usage.getStatus(), usage.getErrorType());
    }

    private EvaluationEvidence toEvidence(EvidenceEntity evidence) {
        return new EvaluationEvidence(evidence.getId(), evidence.getToolExecutionId(), evidence.getSourceType(),
            evidence.getResultPath(), evidence.getEvidenceSummary());
    }

    private EvaluationAnswerClaim toAnswerClaim(AnswerClaimEntity claim, String problemId) {
        return new EvaluationAnswerClaim(claim.getClaimNo(), claim.getClaimType(), claim.getClaimText(),
            conversationMapper.listAnswerClaimEvidenceIds(claim.getId(), problemId));
    }
}
