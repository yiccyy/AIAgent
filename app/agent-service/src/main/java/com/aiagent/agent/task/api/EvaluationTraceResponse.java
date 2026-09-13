package com.aiagent.agent.task.api;

import java.util.List;
import lombok.Getter;

/**
 * 本地评测专用的任务执行追踪，不属于普通用户时间线接口。
 *
 * <p>只有在 app.evaluation.enabled=true 时才会通过内部接口返回，便于规则评测核对
 * 真实工具链、工具结果和证据绑定。</p>
 */
@Getter
public final class EvaluationTraceResponse {

    private final String taskId;
    private final String status;
    private final String outcome;
    private final String finalAnswer;
    private final String errorCode;
    private final String errorMessage;
    private final List<EvaluationToolCall> toolCalls;
    private final List<EvaluationEvidence> evidences;
    private final List<EvaluationAnswerClaim> answerClaims;

    /** 复制评测快照，避免数据库查询结果被调用方修改。 */
    public EvaluationTraceResponse(String taskId, String status, String outcome, String finalAnswer,
        List<EvaluationToolCall> toolCalls, List<EvaluationEvidence> evidences,
        List<EvaluationAnswerClaim> answerClaims) {
        this(taskId, status, outcome, finalAnswer, "", "", toolCalls, evidences, answerClaims);
    }

    /** 返回任务失败信息，便于 Eval 将执行失败与能力评分失败分开统计。 */
    public EvaluationTraceResponse(String taskId, String status, String outcome, String finalAnswer,
        String errorCode, String errorMessage, List<EvaluationToolCall> toolCalls,
        List<EvaluationEvidence> evidences, List<EvaluationAnswerClaim> answerClaims) {
        this.taskId = taskId;
        this.status = status;
        this.outcome = outcome;
        this.finalAnswer = finalAnswer;
        this.errorCode = errorCode;
        this.errorMessage = errorMessage;
        this.toolCalls = List.copyOf(toolCalls);
        this.evidences = List.copyOf(evidences);
        this.answerClaims = List.copyOf(answerClaims);
    }

    public String getErrorCode() { return errorCode; }
    public String getErrorMessage() { return errorMessage; }

    /** 单次工具调用的原始参数和回填模型的结果。 */
    @Getter
    public static final class EvaluationToolCall {

        private final Long id;
        private final String toolCallId;
        private final String toolName;
        private final String argumentsJson;
        private final String resultSentToModel;
        private final String status;
        private final String errorMessage;

        public EvaluationToolCall(Long id, String toolCallId, String toolName, String argumentsJson,
            String resultSentToModel, String status, String errorMessage) {
            this.id = id;
            this.toolCallId = toolCallId;
            this.toolName = toolName;
            this.argumentsJson = argumentsJson;
            this.resultSentToModel = resultSentToModel;
            this.status = status;
            this.errorMessage = errorMessage;
        }
    }

    /** 工具结果登记的证据及其来源工具。 */
    @Getter
    public static final class EvaluationEvidence {

        private final Long id;
        private final Long toolExecutionId;
        private final String sourceType;
        private final String resultPath;
        private final String summary;

        public EvaluationEvidence(Long id, Long toolExecutionId, String sourceType, String resultPath,
            String summary) {
            this.id = id;
            this.toolExecutionId = toolExecutionId;
            this.sourceType = sourceType;
            this.resultPath = resultPath;
            this.summary = summary;
        }
    }

    /** 最终回答断言及其证据 ID，供根因证据门禁使用。 */
    @Getter
    public static final class EvaluationAnswerClaim {

        private final int claimNo;
        private final String type;
        private final String text;
        private final List<Long> evidenceIds;

        public EvaluationAnswerClaim(int claimNo, String type, String text, List<Long> evidenceIds) {
            this.claimNo = claimNo;
            this.type = type;
            this.text = text;
            this.evidenceIds = evidenceIds == null ? List.of() : List.copyOf(evidenceIds);
        }
    }
}
