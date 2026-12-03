package com.aiagent.eval.devops;

import java.util.List;

/** Java Agent 评测追踪快照，字段对应内部评测追踪接口。 */
public final class EvalTrace {

    private final String taskId;
    private final String status;
    private final String outcome;
    private final String finalAnswer;
    private final String errorCode;
    private final String errorMessage;
    private final List<ModelCall> modelCalls;
    private final List<ToolCall> toolCalls;
    private final List<Evidence> evidences;
    private final List<AnswerClaim> answerClaims;
    private final List<String> turnTexts;
    private final List<TurnObservation> turnObservations;

    public EvalTrace(String taskId, String status, String outcome, String finalAnswer,
        List<ToolCall> toolCalls, List<Evidence> evidences, List<AnswerClaim> answerClaims, List<String> turnTexts) {
        this(taskId, status, outcome, finalAnswer, "", "", toolCalls, evidences, answerClaims, turnTexts);
    }

    /** 保留任务错误信息，供评测报告区分执行失败与规则评分失败。 */
    public EvalTrace(String taskId, String status, String outcome, String finalAnswer,
        String errorCode, String errorMessage, List<ToolCall> toolCalls, List<Evidence> evidences,
        List<AnswerClaim> answerClaims, List<String> turnTexts) {
        this(taskId, status, outcome, finalAnswer, errorCode, errorMessage, List.of(), toolCalls,
            evidences, answerClaims, turnTexts, List.of());
    }

    /** 保存多轮任务的模型、工具和 SSE 用户侧耗时观测。 */
    public EvalTrace(String taskId, String status, String outcome, String finalAnswer,
        String errorCode, String errorMessage, List<ModelCall> modelCalls, List<ToolCall> toolCalls,
        List<Evidence> evidences, List<AnswerClaim> answerClaims, List<String> turnTexts,
        List<TurnObservation> turnObservations) {
        this.taskId = taskId;
        this.status = status;
        this.outcome = outcome;
        this.finalAnswer = finalAnswer == null ? "" : finalAnswer;
        this.errorCode = errorCode == null ? "" : errorCode;
        this.errorMessage = errorMessage == null ? "" : errorMessage;
        this.modelCalls = List.copyOf(modelCalls);
        this.toolCalls = List.copyOf(toolCalls);
        this.evidences = List.copyOf(evidences);
        this.answerClaims = List.copyOf(answerClaims);
        this.turnTexts = List.copyOf(turnTexts);
        this.turnObservations = List.copyOf(turnObservations);
    }

    public String getTaskId() { return taskId; }
    public String getStatus() { return status; }
    public String getOutcome() { return outcome; }
    public String getFinalAnswer() { return finalAnswer; }
    public String getErrorCode() { return errorCode; }
    public String getErrorMessage() { return errorMessage; }
    public List<ModelCall> getModelCalls() { return modelCalls; }
    public List<ToolCall> getToolCalls() { return toolCalls; }
    public List<Evidence> getEvidences() { return evidences; }
    public List<AnswerClaim> getAnswerClaims() { return answerClaims; }
    public List<String> getTurnTexts() { return turnTexts; }
    public List<TurnObservation> getTurnObservations() { return turnObservations; }

    /** 一次模型调用的供应商用量和服务端耗时。 */
    public static final class ModelCall {
        private final String taskId;
        private final int modelRequestNumber;
        private final String usageSource;
        private final Integer promptTokens;
        private final Integer completionTokens;
        private final Integer totalTokens;
        private final Long firstTokenDurationMs;
        private final long durationMs;
        private final String status;
        private final String errorType;

        public ModelCall(String taskId, int modelRequestNumber, String usageSource,
            Integer promptTokens, Integer completionTokens, Integer totalTokens,
            Long firstTokenDurationMs, long durationMs, String status, String errorType) {
            this.taskId = taskId;
            this.modelRequestNumber = modelRequestNumber;
            this.usageSource = usageSource == null ? "" : usageSource;
            this.promptTokens = promptTokens;
            this.completionTokens = completionTokens;
            this.totalTokens = totalTokens;
            this.firstTokenDurationMs = firstTokenDurationMs;
            this.durationMs = durationMs;
            this.status = status == null ? "" : status;
            this.errorType = errorType == null ? "" : errorType;
        }

        public String getTaskId() { return taskId; }
        public int getModelRequestNumber() { return modelRequestNumber; }
        public String getUsageSource() { return usageSource; }
        public Integer getPromptTokens() { return promptTokens; }
        public Integer getCompletionTokens() { return completionTokens; }
        public Integer getTotalTokens() { return totalTokens; }
        public Long getFirstTokenDurationMs() { return firstTokenDurationMs; }
        public long getDurationMs() { return durationMs; }
        public String getStatus() { return status; }
        public String getErrorType() { return errorType; }
        public boolean hasTokenUsage() { return totalTokens != null; }
    }

    /** 一轮用户请求从发起到首段内容和 SSE 结束的真实客户端耗时。 */
    public static final class TurnObservation {
        private final String taskId;
        private final Long firstTokenDurationMs;
        private final long totalDurationMs;

        public TurnObservation(String taskId, Long firstTokenDurationMs, long totalDurationMs) {
            this.taskId = taskId;
            this.firstTokenDurationMs = firstTokenDurationMs;
            this.totalDurationMs = totalDurationMs;
        }

        public String getTaskId() { return taskId; }
        public Long getFirstTokenDurationMs() { return firstTokenDurationMs; }
        public long getTotalDurationMs() { return totalDurationMs; }
    }

    /** 一次工具调用及其回填模型的内容。 */
    public static final class ToolCall {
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

        public ToolCall(Long id, String toolCallId, String toolName, String argumentsJson,
            String resultSentToModel, String status, String errorMessage) {
            this(id, toolCallId, toolName, argumentsJson, resultSentToModel, status, "",
                errorMessage, 0, null);
        }

        public ToolCall(Long id, String toolCallId, String toolName, String argumentsJson,
            String resultSentToModel, String status, String errorType, String errorMessage,
            int attempts, Long durationMillis) {
            this.id = id;
            this.toolCallId = toolCallId;
            this.toolName = toolName == null ? "" : toolName;
            this.argumentsJson = argumentsJson == null ? "{}" : argumentsJson;
            this.resultSentToModel = resultSentToModel == null ? "" : resultSentToModel;
            this.status = status == null ? "" : status;
            this.errorType = errorType == null ? "" : errorType;
            this.errorMessage = errorMessage == null ? "" : errorMessage;
            this.attempts = attempts;
            this.durationMillis = durationMillis;
        }
        public Long getId() { return id; }
        public String getToolCallId() { return toolCallId; }
        public String getToolName() { return toolName; }
        public String getArgumentsJson() { return argumentsJson; }
        public String getResultSentToModel() { return resultSentToModel; }
        public String getStatus() { return status; }
        public String getErrorType() { return errorType; }
        public String getErrorMessage() { return errorMessage; }
        public int getAttempts() { return attempts; }
        public Long getDurationMillis() { return durationMillis; }
    }

    /** 工具结果登记的证据。 */
    public static final class Evidence {
        private final Long id;
        private final Long toolExecutionId;
        private final String summary;

        public Evidence(Long id, Long toolExecutionId, String summary) {
            this.id = id;
            this.toolExecutionId = toolExecutionId;
            this.summary = summary == null ? "" : summary;
        }
        public Long getId() { return id; }
        public Long getToolExecutionId() { return toolExecutionId; }
        public String getSummary() { return summary; }
    }

    /** 最终回答断言及其证据绑定。 */
    public static final class AnswerClaim {
        private final String type;
        private final String text;
        private final List<Long> evidenceIds;

        public AnswerClaim(String type, String text, List<Long> evidenceIds) {
            this.type = type == null ? "" : type;
            this.text = text == null ? "" : text;
            this.evidenceIds = evidenceIds == null ? List.of() : List.copyOf(evidenceIds);
        }
        public String getType() { return type; }
        public String getText() { return text; }
        public List<Long> getEvidenceIds() { return evidenceIds; }
    }
}
