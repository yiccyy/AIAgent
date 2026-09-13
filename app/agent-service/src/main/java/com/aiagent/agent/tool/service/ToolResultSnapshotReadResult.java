package com.aiagent.agent.tool.service;

/**
 * 工具结果快照回读结果，区分读取成功、快照不可用和索引不存在。
 */
public final class ToolResultSnapshotReadResult {

    private final boolean available;
    private final boolean found;
    private final String content;
    private final int offset;
    private final int nextOffset;
    private final int totalCharacters;
    private final String contentHash;
    private final String message;

    private ToolResultSnapshotReadResult(boolean available, boolean found, String content, int offset,
        int nextOffset, int totalCharacters, String contentHash, String message) {
        this.available = available;
        this.found = found;
        this.content = content;
        this.offset = offset;
        this.nextOffset = nextOffset;
        this.totalCharacters = totalCharacters;
        this.contentHash = contentHash;
        this.message = message;
    }

    /** 创建成功回读结果，保留分页位置和原始内容完整性信息。 */
    public static ToolResultSnapshotReadResult found(String content, int offset, int nextOffset,
        int totalCharacters, String contentHash) {
        return new ToolResultSnapshotReadResult(true, true, content, offset, nextOffset,
            totalCharacters, contentHash, null);
    }

    /** 创建索引不存在结果，避免把缺失快照误报成空内容。 */
    public static ToolResultSnapshotReadResult notFound(String message) {
        return new ToolResultSnapshotReadResult(true, false, null, 0, 0, -1, null, message);
    }

    /** 创建当前快照读取能力不可用结果。 */
    public static ToolResultSnapshotReadResult unavailable(String message) {
        return new ToolResultSnapshotReadResult(false, false, null, 0, 0, -1, null, message);
    }

    public boolean available() {
        return available;
    }

    public boolean found() {
        return found;
    }

    public String content() {
        return content;
    }

    public int offset() {
        return offset;
    }

    public int nextOffset() {
        return nextOffset;
    }

    public int totalCharacters() {
        return totalCharacters;
    }

    public String contentHash() {
        return contentHash;
    }

    public String message() {
        return message;
    }
}
