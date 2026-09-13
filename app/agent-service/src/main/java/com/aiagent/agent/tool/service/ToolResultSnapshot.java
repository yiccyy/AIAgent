package com.aiagent.agent.tool.service;

import com.aiagent.agent.tool.model.ToolExecutionResult;

/**
 * 工具原始结果快照请求，隔离结果处理流程和未来的外部存储实现。
 */
public final class ToolResultSnapshot {

    private final String taskId;
    private final ToolExecutionResult result;
    private final String rawResult;
    private final String contentHash;
    private final long sizeBytes;

    /** 保存快照所需的任务、工具结果、原文和完整性信息。 */
    public ToolResultSnapshot(String taskId, ToolExecutionResult result, String rawResult,
        String contentHash, long sizeBytes) {
        this.taskId = taskId;
        this.result = result;
        this.rawResult = rawResult;
        this.contentHash = contentHash;
        this.sizeBytes = sizeBytes;
    }

    public String taskId() {
        return taskId;
    }

    public ToolExecutionResult result() {
        return result;
    }

    public String rawResult() {
        return rawResult;
    }

    public String contentHash() {
        return contentHash;
    }

    public long sizeBytes() {
        return sizeBytes;
    }
}
