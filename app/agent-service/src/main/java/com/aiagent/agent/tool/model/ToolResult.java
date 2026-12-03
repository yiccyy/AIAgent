package com.aiagent.agent.tool.model;

import java.util.Objects;

/** 工具执行后供模型继续推理的统一结果消息。 */
public final class ToolResult {

    private final String toolCallId;
    private final String toolName;
    private final String content;
    /** Harness 内部保存的快照引用，小结果老化前不进入模型正文。 */
    private final String snapshotKey;

    public ToolResult(String toolCallId, String toolName, String content) {
        this(toolCallId, toolName, content, null);
    }

    /** 创建模型结果消息，并在内部保留后续老化需要的快照引用。 */
    public ToolResult(String toolCallId, String toolName, String content, String snapshotKey) {
        this.toolCallId = Objects.requireNonNull(toolCallId);
        this.toolName = Objects.requireNonNull(toolName);
        this.content = content == null ? "" : content;
        this.snapshotKey = snapshotKey;
    }

    public String toolCallId() {
        return toolCallId;
    }

    public String toolName() {
        return toolName;
    }

    public String content() {
        return content;
    }

    public String snapshotKey() {
        return snapshotKey;
    }
}
