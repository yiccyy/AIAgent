package com.aiagent.agent.task.model;

import com.aiagent.agent.tool.model.ToolExecutionResult;

import java.util.List;
import lombok.EqualsAndHashCode;
import lombok.ToString;

/**
 * Agent 任务结束后需要一次性保存的结果。
 */
@EqualsAndHashCode
@ToString
public final class TaskResult {

    private final String status;
    private final String assistantContent;
    private final int modelRequestCount;
    private final String errorCode;
    private final String errorMessage;
    private final String outcome;
    private final String waitingData;
    private final String stopReason;
    private final List<ToolExecutionResult> toolExecutions;
    /** Harness 校验通过的回答断言，知识答疑和失败任务为空。 */
    private final List<AnswerClaim> answerClaims;

    /** 1、接收任务最终状态和内容；2、复制为不可变工具执行列表。 */
    public TaskResult(String status, String assistantContent, int modelRequestCount, String errorCode,
        String errorMessage, List<ToolExecutionResult> toolExecutions) {
        this(status, assistantContent, modelRequestCount, errorCode, errorMessage, null, null, null,
            toolExecutions, List.of());
    }

    public TaskResult(String status, String assistantContent, int modelRequestCount, String errorCode,
        String errorMessage, String outcome, String stopReason, List<ToolExecutionResult> toolExecutions) {
        this(status, assistantContent, modelRequestCount, errorCode, errorMessage, outcome, null, stopReason,
            toolExecutions, List.of());
    }

    public TaskResult(String status, String assistantContent, int modelRequestCount, String errorCode,
        String errorMessage, String outcome, String waitingData, String stopReason,
        List<ToolExecutionResult> toolExecutions) {
        this(status, assistantContent, modelRequestCount, errorCode, errorMessage, outcome, waitingData, stopReason,
            toolExecutions, List.of());
    }

    /** 保存带证据断言的最终任务结果，供事务内同时写入回答和证据关系。 */
    public TaskResult(String status, String assistantContent, int modelRequestCount, String errorCode,
        String errorMessage, String outcome, String waitingData, String stopReason,
        List<ToolExecutionResult> toolExecutions, List<AnswerClaim> answerClaims) {
        this.status = status;
        this.assistantContent = assistantContent;
        this.modelRequestCount = modelRequestCount;
        this.errorCode = errorCode;
        this.errorMessage = errorMessage;
        this.outcome = outcome;
        this.waitingData = waitingData;
        this.stopReason = stopReason;
        this.toolExecutions = toolExecutions == null ? List.of() : List.copyOf(toolExecutions);
        this.answerClaims = answerClaims == null ? List.of() : List.copyOf(answerClaims);
    }

    public String status() {
        return status;
    }

    public String assistantContent() {
        return assistantContent;
    }

    public int modelRequestCount() {
        return modelRequestCount;
    }

    public String errorCode() {
        return errorCode;
    }

    public String errorMessage() {
        return errorMessage;
    }

    public String outcome() {
        return outcome;
    }

    public String waitingData() {
        return waitingData;
    }

    public String stopReason() {
        return stopReason;
    }

    public List<ToolExecutionResult> toolExecutions() {
        return toolExecutions;
    }

    public List<AnswerClaim> answerClaims() {
        return answerClaims;
    }
}
