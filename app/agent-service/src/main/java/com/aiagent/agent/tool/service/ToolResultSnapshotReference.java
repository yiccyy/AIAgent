package com.aiagent.agent.tool.service;

/**
 * 工具原始结果快照的定位结果，未来可扩展过期时间和分页能力。
 */
public final class ToolResultSnapshotReference {

    private final String storageKey;
    private final boolean available;

    private ToolResultSnapshotReference(String storageKey, boolean available) {
        this.storageKey = storageKey;
        this.available = available;
    }

    /** 创建暂未落存储的引用，避免使用虚假的路径误导后续回读。 */
    public static ToolResultSnapshotReference unavailable() {
        return new ToolResultSnapshotReference(null, false);
    }

    /** 创建已经可以回读的快照引用，KV 的具体 key 由存储实现生成。 */
    public static ToolResultSnapshotReference available(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) {
            throw new IllegalArgumentException("快照 key 不能为空");
        }
        return new ToolResultSnapshotReference(storageKey, true);
    }

    public String storageKey() {
        return storageKey;
    }

    public boolean available() {
        return available;
    }
}
