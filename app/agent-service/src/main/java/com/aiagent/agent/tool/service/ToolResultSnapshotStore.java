package com.aiagent.agent.tool.service;

/**
 * 工具原始结果快照存储抽象，模型上下文处理不依赖具体对象存储产品。
 */
public interface ToolResultSnapshotStore {

    /** 保存大工具结果的原始快照，并返回供模型回读的 KV key。 */
    ToolResultSnapshotReference save(ToolResultSnapshot snapshot);
}
