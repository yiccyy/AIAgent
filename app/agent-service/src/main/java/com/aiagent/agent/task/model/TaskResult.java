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
    /** 是否为普通交流响应；普通交流不需要问题证据闭环。 */
    private final boolean chatResponse;

    /** 1、接收任务最终状态和内容；2、复制为不可变工具执行列表。 */
    public TaskResult(String status, String assistantContent, int modelRequestCount, String errorCode,
        String errorMessage, List<ToolExecutionResult> toolExecutions) {
        this(status, assistantContent, modelRequestCount, errorCode, errorMessage, null, null, null,
            toolExecutions, false);
    }

    public TaskResult(String status, String assistantContent, int modelRequestCount, String errorCode,
        String errorMessage, String outcome, String stopReason, List<ToolExecutionResult> toolExecutions) {
        this(status, assistantContent, modelRequestCount, errorCode, errorMessage, outcome, null, stopReason,
            toolExecutions, false);
    }

    public TaskResult(String status, String assistantContent, int modelRequestCount, String errorCode,
        String errorMessage, String outcome, String waitingData, String stopReason,
        List<ToolExecutionResult> toolExecutions) {
        this(status, assistantContent, modelRequestCount, errorCode, errorMessage, outcome, waitingData, stopReason,
            toolExecutions, false);
    }

    /** 保存带闲聊标记的任务结果，避免把普通交流误判为缺少排障证据。 */
    public TaskResult(String status, String assistantContent, int modelRequestCount, String errorCode,
        String errorMessage, String outcome, String waitingData, String stopReason,
        List<ToolExecutionResult> toolExecutions, boolean chatResponse) {
        this.status = status;
        this.assistantContent = assistantContent;
        this.modelRequestCount = modelRequestCount;
        this.errorCode = errorCode;
        this.errorMessage = errorMessage;
        this.outcome = outcome;
        this.waitingData = waitingData;
        this.stopReason = stopReason;
        this.toolExecutions = toolExecutions == null ? List.of() : List.copyOf(toolExecutions);
        this.chatResponse = chatResponse;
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

    public boolean chatResponse() {
        return chatResponse;
    }
}
