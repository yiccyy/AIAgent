package com.aiagent.agent.conversation.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 工具侧排障进度的结构化存储模型。
 *
 * <p>该对象只保存由工具结果支持的检查进度，不承担用户与助手历史会话摘要职责。</p>
 */
public class ToolProgressSummary {

    public static final int CURRENT_VERSION = 1;

    private int version = CURRENT_VERSION;
    private String problemId;
    private List<Item> completedChecks = new ArrayList<>();
    private List<Item> confirmedFindings = new ArrayList<>();
    private List<Item> excludedDirections = new ArrayList<>();
    private List<Item> pendingItems = new ArrayList<>();

    public int getVersion() {
        return version;
    }

    public void setVersion(int version) {
        this.version = version;
    }

    public String getProblemId() {
        return problemId;
    }

    public void setProblemId(String problemId) {
        this.problemId = problemId;
    }

    public List<Item> getCompletedChecks() {
        return completedChecks;
    }

    public void setCompletedChecks(List<Item> completedChecks) {
        this.completedChecks = copyItems(completedChecks);
    }

    public List<Item> getConfirmedFindings() {
        return confirmedFindings;
    }

    public void setConfirmedFindings(List<Item> confirmedFindings) {
        this.confirmedFindings = copyItems(confirmedFindings);
    }

    public List<Item> getExcludedDirections() {
        return excludedDirections;
    }

    public void setExcludedDirections(List<Item> excludedDirections) {
        this.excludedDirections = copyItems(excludedDirections);
    }

    public List<Item> getPendingItems() {
        return pendingItems;
    }

    public void setPendingItems(List<Item> pendingItems) {
        this.pendingItems = copyItems(pendingItems);
    }

    private List<Item> copyItems(List<Item> items) {
        return items == null ? new ArrayList<>() : new ArrayList<>(items);
    }

    /** 工具进度条目；相同 groupKey 的多个调用会合并为同一项。 */
    public static class Item {

        private String groupKey;
        private String text;
        private List<String> toolCallIds = new ArrayList<>();
        private List<Long> evidenceIds = new ArrayList<>();
        private List<String> keyQuotes = new ArrayList<>();
        private List<String> snapshotKeys = new ArrayList<>();

        public String getGroupKey() {
            return groupKey;
        }

        public void setGroupKey(String groupKey) {
            this.groupKey = groupKey;
        }

        public String getText() {
            return text;
        }

        public void setText(String text) {
            this.text = text;
        }

        public List<String> getToolCallIds() {
            return toolCallIds;
        }

        public void setToolCallIds(List<String> toolCallIds) {
            this.toolCallIds = copyStrings(toolCallIds);
        }

        public List<Long> getEvidenceIds() {
            return evidenceIds;
        }

        public void setEvidenceIds(List<Long> evidenceIds) {
            this.evidenceIds = evidenceIds == null ? new ArrayList<>() : new ArrayList<>(evidenceIds);
        }

        public List<String> getKeyQuotes() {
            return keyQuotes;
        }

        public void setKeyQuotes(List<String> keyQuotes) {
            this.keyQuotes = copyStrings(keyQuotes);
        }

        public List<String> getSnapshotKeys() {
            return snapshotKeys;
        }

        public void setSnapshotKeys(List<String> snapshotKeys) {
            this.snapshotKeys = copyStrings(snapshotKeys);
        }

        private List<String> copyStrings(List<String> values) {
            return values == null ? new ArrayList<>() : new ArrayList<>(values);
        }
    }
}
