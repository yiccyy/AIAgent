package com.aiagent.agent.tool.service;

/**
 * 工具结果快照回读请求，使用偏移量和长度控制单次进入模型的内容体积。
 */
public final class ToolResultSnapshotReadRequest {

    private final String snapshotKey;
    private final int offset;
    private final int limit;

    /** 创建带索引、偏移量和读取上限的快照回读请求。 */
    public ToolResultSnapshotReadRequest(String snapshotKey, int offset, int limit) {
        this.snapshotKey = snapshotKey;
        this.offset = offset;
        this.limit = limit;
    }

    public String snapshotKey() {
        return snapshotKey;
    }

    public int offset() {
        return offset;
    }

    public int limit() {
        return limit;
    }
}
