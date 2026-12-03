package com.aiagent.agent.conversation.service;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.conversation.model.ToolProgressSummary;
import com.aiagent.agent.conversation.model.ToolProgressSummary.Item;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** 负责工具进度摘要的 JSON 编解码、问题范围校验和模型可读文本生成。 */
@Component
public class ToolSummaryCodec {

    public static final String CONTEXT_PREFIX = "历史排障进度，仅包含工具检查和证据：\n";

    private static final int MAX_LEGACY_LENGTH = 2000;

    private final ObjectMapper objectMapper;

    public ToolSummaryCodec(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /** 读取已保存摘要；旧文本格式会被保留为兼容检查项，避免升级时静默丢失信息。 */
    public ToolProgressSummary readOrCreate(String value, String problemId) {
        if (value == null || value.isBlank()) {
            return empty(problemId);
        }
        try {
            ToolProgressSummary summary = objectMapper.readValue(value, ToolProgressSummary.class);
            if (!sameProblem(summary.getProblemId(), problemId)) {
                return empty(problemId);
            }
            normalize(summary);
            return summary;
        } catch (JacksonException exception) {
            return fromLegacy(value, problemId);
        }
    }

    /** 解析摘要模型返回的 JSON；格式错误时禁止进入持久化和模型上下文。 */
    public ToolProgressSummary readModelResult(String value, String problemId) {
        try {
            ToolProgressSummary summary = objectMapper.readValue(stripCodeFence(value), ToolProgressSummary.class);
            summary.setVersion(ToolProgressSummary.CURRENT_VERSION);
            summary.setProblemId(problemId);
            normalize(summary);
            return summary;
        } catch (JacksonException | IllegalArgumentException exception) {
            throw AgentException.conflict("工具排障进度摘要格式无效，未更新摘要");
        }
    }

    /** 将结构化工具进度编码为稳定 JSON，供 MySQL 和 Redis 保存。 */
    public String write(ToolProgressSummary summary) {
        try {
            return objectMapper.writeValueAsString(summary);
        } catch (JacksonException exception) {
            throw AgentException.conflict("工具排障进度摘要序列化失败，未更新摘要");
        }
    }

    /** 只返回属于当前问题的摘要，防止同一会话中的不同问题互相污染。 */
    public String selectForProblem(String value, String problemId) {
        if (value == null || value.isBlank()) {
            return null;
        }
        ToolProgressSummary summary = readOrCreate(value, problemId);
        return isEmpty(summary) ? null : write(summary);
    }

    /** 按约定的四段中文格式生成模型上下文，内部 JSON 不直接暴露给模型。 */
    public String renderForModel(String value, String problemId) {
        if (value == null || value.isBlank()) {
            return "";
        }
        ToolProgressSummary summary = readOrCreate(value, problemId);
        if (isEmpty(summary)) {
            return "";
        }
        StringBuilder content = new StringBuilder(CONTEXT_PREFIX);
        appendSection(content, "已经做了什么", summary.getCompletedChecks());
        appendSection(content, "已经确认了什么", summary.getConfirmedFindings());
        appendSection(content, "已经排除了什么", summary.getExcludedDirections());
        appendSection(content, "还差什么", summary.getPendingItems());
        return content.toString();
    }

    /** 返回当前问题摘要已覆盖的工具调用，供后续安全移除原始工具交互。 */
    public Set<String> readToolCallIds(String value, String problemId) {
        if (value == null || value.isBlank()) {
            return Set.of();
        }
        ToolProgressSummary summary = readOrCreate(value, problemId);
        Set<String> toolCallIds = new LinkedHashSet<>();
        collectToolCallIds(toolCallIds, summary.getCompletedChecks());
        collectToolCallIds(toolCallIds, summary.getConfirmedFindings());
        collectToolCallIds(toolCallIds, summary.getExcludedDirections());
        collectToolCallIds(toolCallIds, summary.getPendingItems());
        return Set.copyOf(toolCallIds);
    }

    /** 创建当前版本的空摘要。 */
    public ToolProgressSummary empty(String problemId) {
        ToolProgressSummary summary = new ToolProgressSummary();
        summary.setVersion(ToolProgressSummary.CURRENT_VERSION);
        summary.setProblemId(problemId);
        return summary;
    }

    private void appendSection(StringBuilder content, String title, List<Item> items) {
        content.append('【').append(title).append("】\n");
        if (items.isEmpty()) {
            content.append("- 暂无\n");
            return;
        }
        for (Item item : items) {
            content.append("- ").append(item.getText()).append('\n');
            appendValues(content, "关键原文", item.getKeyQuotes());
            appendValues(content, "证据编号", item.getEvidenceIds());
            appendValues(content, "来源调用", item.getToolCallIds());
            appendValues(content, "完整结果位置", item.getSnapshotKeys());
        }
    }

    private void appendValues(StringBuilder content, String label, List<?> values) {
        if (values != null && !values.isEmpty()) {
            content.append("  ").append(label).append("：").append(values).append('\n');
        }
    }

    /** 汇总摘要条目显式引用的工具调用标识，不从文本推断关联。 */
    private void collectToolCallIds(Set<String> target, List<Item> items) {
        for (Item item : items) {
            item.getToolCallIds().stream().filter(id -> id != null && !id.isBlank()).forEach(target::add);
        }
    }

    private ToolProgressSummary fromLegacy(String value, String problemId) {
        ToolProgressSummary summary = empty(problemId);
        Item item = new Item();
        item.setGroupKey("legacy_tool_summary");
        item.setText("旧格式工具摘要：" + limit(value));
        summary.getCompletedChecks().add(item);
        return summary;
    }

    private void normalize(ToolProgressSummary summary) {
        summary.setCompletedChecks(summary.getCompletedChecks());
        summary.setConfirmedFindings(summary.getConfirmedFindings());
        summary.setExcludedDirections(summary.getExcludedDirections());
        summary.setPendingItems(summary.getPendingItems());
    }

    private boolean isEmpty(ToolProgressSummary summary) {
        return summary.getCompletedChecks().isEmpty() && summary.getConfirmedFindings().isEmpty()
            && summary.getExcludedDirections().isEmpty() && summary.getPendingItems().isEmpty();
    }

    private boolean sameProblem(String storedProblemId, String currentProblemId) {
        return Objects.equals(storedProblemId, currentProblemId);
    }

    private String stripCodeFence(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("摘要为空");
        }
        String stripped = value.trim();
        if (!stripped.startsWith("```")) {
            return stripped;
        }
        int firstLineEnd = stripped.indexOf('\n');
        int lastFence = stripped.lastIndexOf("```");
        if (firstLineEnd < 0 || lastFence <= firstLineEnd) {
            throw new IllegalArgumentException("摘要代码块不完整");
        }
        return stripped.substring(firstLineEnd + 1, lastFence).trim();
    }

    private String limit(String value) {
        return value.length() <= MAX_LEGACY_LENGTH ? value : value.substring(0, MAX_LEGACY_LENGTH) + "…";
    }
}
