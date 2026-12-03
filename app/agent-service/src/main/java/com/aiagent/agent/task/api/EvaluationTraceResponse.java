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
    private final List<EvaluationModelCall> modelCalls;
    private final List<EvaluationToolCall> toolCalls;
    private final List<EvaluationEvidence> evidences;
    private final List<EvaluationAnswerClaim> answerClaims;

    /** 复制评测快照，避免数据库查询结果被调用方修改。 */
    public EvaluationTraceResponse(String taskId, String status, String outcome, String finalAnswer,
        List<EvaluationToolCall> toolCalls, List<EvaluationEvidence> evidences,
        List<EvaluationAnswerClaim> answerClaims) {
        this(taskId, status, outcome, finalAnswer, "", "", List.of(), toolCalls, evidences, answerClaims);
    }

    /** 返回任务失败信息，便于 Eval 将执行失败与能力评分失败分开统计。 */
    public EvaluationTraceResponse(String taskId, String status, String outcome, String finalAnswer,
        String errorCode, String errorMessage, List<EvaluationToolCall> toolCalls,
        List<EvaluationEvidence> evidences, List<EvaluationAnswerClaim> answerClaims) {
        this(taskId, status, outcome, finalAnswer, errorCode, errorMessage, List.of(), toolCalls,
            evidences, answerClaims);
    }

    /** 返回模型、工具和证据全链路观测数据，供无面板评测报告聚合。 */
    public EvaluationTraceResponse(String taskId, String status, String outcome, String finalAnswer,
        String errorCode, String errorMessage, List<EvaluationModelCall> modelCalls,
        List<EvaluationToolCall> toolCalls, List<EvaluationEvidence> evidences,
        List<EvaluationAnswerClaim> answerClaims) {
        this.taskId = taskId;
        this.status = status;
        this.outcome = outcome;
        this.finalAnswer = finalAnswer;
        this.errorCode = errorCode;
        this.errorMessage = errorMessage;
        this.modelCalls = List.copyOf(modelCalls);
        this.toolCalls = List.copyOf(toolCalls);
        this.evidences = List.copyOf(evidences);
        this.answerClaims = List.copyOf(answerClaims);
    }

    public String getErrorCode() { return errorCode; }
    public String getErrorMessage() { return errorMessage; }

    /** 单次模型调用的 Token 和耗时。 */
    @Getter
    public static final class EvaluationModelCall {

        private final int modelRequestNumber;
        private final String usageSource;
        private final Integer promptTokens;
        private final Integer completionTokens;
        private final Integer totalTokens;
        private final Long firstTokenDurationMs;
        private final long durationMs;
        private final String status;
        private final String errorType;

        public EvaluationModelCall(int modelRequestNumber, String usageSource, Integer promptTokens,
            Integer completionTokens, Integer totalTokens, Long firstTokenDurationMs,
            long durationMs, String status, String errorType) {
            this.modelRequestNumber = modelRequestNumber;
            this.usageSource = usageSource;
            this.promptTokens = promptTokens;
            this.completionTokens = completionTokens;
            this.totalTokens = totalTokens;
            this.firstTokenDurationMs = firstTokenDurationMs;
            this.durationMs = durationMs;
            this.status = status;
            this.errorType = errorType;
        }
    }

    /** 单次工具调用的原始参数和回填模型的结果。 */
    @Getter
    public static final class EvaluationToolCall {

        private final Long id;
        private final String toolCallId;
        private final String toolName;
        private final String argumentsJson;
        private final String resultSentToModel;
        private final String status;
        private final String errorType;
        private final String errorMessage;
        private final int attempts;
        private final Long durationMillis;

        public EvaluationToolCall(Long id, String toolCallId, String toolName, String argumentsJson,
            String resultSentToModel, String status, String errorMessage) {
            this(id, toolCallId, toolName, argumentsJson, resultSentToModel, status, null,
                errorMessage, 0, null);
        }

        /** 返回工具终态、重试次数和耗时，避免评测端再次推算数据库生命周期。 */
        public EvaluationToolCall(Long id, String toolCallId, String toolName, String argumentsJson,
            String resultSentToModel, String status, String errorType, String errorMessage,
            int attempts, Long durationMillis) {
            this.id = id;
            this.toolCallId = toolCallId;
            this.toolName = toolName;
            this.argumentsJson = argumentsJson;
            this.resultSentToModel = resultSentToModel;
            this.status = status;
            this.errorType = errorType;
            this.errorMessage = errorMessage;
            this.attempts = attempts;
            this.durationMillis = durationMillis;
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
