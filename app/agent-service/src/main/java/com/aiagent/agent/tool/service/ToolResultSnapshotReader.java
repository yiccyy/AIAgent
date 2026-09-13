package com.aiagent.agent.tool.service;

/**
 * 工具结果快照回读抽象，模型只能通过该边界按任务和快照索引读取原始结果片段。
 */
public interface ToolResultSnapshotReader {

    /** 按当前任务和 KV 索引读取指定片段，具体存储介质由实现负责。 */
    ToolResultSnapshotReadResult read(String taskId, ToolResultSnapshotReadRequest request);
}
