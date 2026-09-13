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
    private final List<ToolCall> toolCalls;
    private final List<Evidence> evidences;
    private final List<AnswerClaim> answerClaims;
    private final List<String> turnTexts;

    public EvalTrace(String taskId, String status, String outcome, String finalAnswer,
        List<ToolCall> toolCalls, List<Evidence> evidences, List<AnswerClaim> answerClaims, List<String> turnTexts) {
        this(taskId, status, outcome, finalAnswer, "", "", toolCalls, evidences, answerClaims, turnTexts);
    }

    /** 保留任务错误信息，供评测报告区分执行失败与规则评分失败。 */
    public EvalTrace(String taskId, String status, String outcome, String finalAnswer,
        String errorCode, String errorMessage, List<ToolCall> toolCalls, List<Evidence> evidences,
        List<AnswerClaim> answerClaims, List<String> turnTexts) {
        this.taskId = taskId;
        this.status = status;
        this.outcome = outcome;
        this.finalAnswer = finalAnswer == null ? "" : finalAnswer;
        this.errorCode = errorCode == null ? "" : errorCode;
        this.errorMessage = errorMessage == null ? "" : errorMessage;
        this.toolCalls = List.copyOf(toolCalls);
        this.evidences = List.copyOf(evidences);
        this.answerClaims = List.copyOf(answerClaims);
        this.turnTexts = List.copyOf(turnTexts);
    }

    public String getTaskId() { return taskId; }
    public String getStatus() { return status; }
    public String getOutcome() { return outcome; }
    public String getFinalAnswer() { return finalAnswer; }
    public String getErrorCode() { return errorCode; }
    public String getErrorMessage() { return errorMessage; }
    public List<ToolCall> getToolCalls() { return toolCalls; }
    public List<Evidence> getEvidences() { return evidences; }
    public List<AnswerClaim> getAnswerClaims() { return answerClaims; }
    public List<String> getTurnTexts() { return turnTexts; }

    /** 一次工具调用及其回填模型的内容。 */
    public static final class ToolCall {
        private final Long id;
        private final String toolCallId;
        private final String toolName;
        private final String argumentsJson;
        private final String resultSentToModel;
        private final String status;
        private final String errorMessage;

        public ToolCall(Long id, String toolCallId, String toolName, String argumentsJson,
            String resultSentToModel, String status, String errorMessage) {
            this.id = id;
            this.toolCallId = toolCallId;
            this.toolName = toolName == null ? "" : toolName;
            this.argumentsJson = argumentsJson == null ? "{}" : argumentsJson;
            this.resultSentToModel = resultSentToModel == null ? "" : resultSentToModel;
            this.status = status == null ? "" : status;
            this.errorMessage = errorMessage == null ? "" : errorMessage;
        }
        public Long getId() { return id; }
        public String getToolCallId() { return toolCallId; }
        public String getToolName() { return toolName; }
        public String getArgumentsJson() { return argumentsJson; }
        public String getResultSentToModel() { return resultSentToModel; }
        public String getStatus() { return status; }
        public String getErrorMessage() { return errorMessage; }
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
