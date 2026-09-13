package com.aiagent.agent.problem.service;

import com.aiagent.agent.problem.entity.EvidenceEntity;
import com.aiagent.agent.task.model.AnswerEvidence;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 将内部证据记录转换为用户可以理解的短摘要。
 *
 * <p>这里不让模型重新解释证据，而是由 Harness 从已落库 JSON 中提取有限字段，
 * 这样展示内容仍然受证据原文约束，同时避免把整段日志或指标直接塞进回答。</p>
 */
@Service
@RequiredArgsConstructor
public class EvidencePresentationService {

    private static final int MAX_HIGHLIGHTS = 8;
    private static final int MAX_FIELD_LENGTH = 100;
    private static final int MAX_SUMMARY_LENGTH = 420;
    /** 绝对时间按 UTC 输出，业务数据时间仍保留数据库中的业务日历字段。 */
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter
        .ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC);
    private static final Map<String, String> FIELD_LABELS = Map.ofEntries(
        Map.entry("mid", "用户"),
        Map.entry("season_id", "seasonid"),
        Map.entry("seasonId", "seasonid"),
        Map.entry("ep_id", "epid"),
        Map.entry("epId", "epid"),
        Map.entry("coupon_scope", "优惠券适用范围"),
        Map.entry("current_content_type", "当前内容类型"),
        Map.entry("coupon_received", "已领取优惠券"),
        Map.entry("coupon_status", "优惠券状态"),
        Map.entry("card_type", "卡类型"),
        Map.entry("membership_type", "会员类型"),
        Map.entry("membership_status", "会员状态"),
        Map.entry("product_name", "产品"),
        Map.entry("benefit_scope", "权益范围"),
        Map.entry("entitlement_scope", "权益范围"),
        Map.entry("valid_until", "有效期至"),
        Map.entry("expire_at", "有效期至"),
        Map.entry("is_valid", "是否有效"),
        Map.entry("expired", "已过期"),
        Map.entry("code", "返回码"),
        Map.entry("message", "返回消息"),
        Map.entry("resultType", "结果类型"),
        Map.entry("total", "结果数量"),
        Map.entry("timestamp", "时间"),
        Map.entry("method", "接口"),
        Map.entry("path", "接口路径"),
        Map.entry("__name__", "指标"),
        Map.entry("env", "环境"),
        Map.entry("instance_name", "实例"));

    private final ObjectMapper objectMapper;

    /** 生成面向用户的证据对象，保留内部编号但不把编号作为主要阅读内容。 */
    public AnswerEvidence toAnswerEvidence(EvidenceEntity evidence) {
        JsonNode root = parse(evidence.getEvidenceSummary());
        List<String> highlights = new ArrayList<>();
        collectHighlights(root == null ? null : root.get("result"), highlights, new HashSet<>(), 0);
        String description = text(root == null ? null : root.get("description"));
        String summary = buildSummary(description, highlights);
        return new AnswerEvidence(evidence.getId(), sourceLabel(evidence.getSourceType()),
            observedAt(evidence), summary);
    }

    /** 将结构化证据压缩成回答中的依据短句，供实时回答和历史兼容逻辑复用。 */
    public String renderEvidence(AnswerEvidence evidence) {
        return evidence.sourceLabel() + "（" + evidence.observedAt() + "）：" + evidence.summary();
    }

    /** 只提取稳定的关键字段，不把日志原文完整暴露到回答中。 */
    private void collectHighlights(JsonNode node, List<String> highlights, Set<String> seen, int depth) {
        if (node == null || depth > 6 || highlights.size() >= MAX_HIGHLIGHTS) {
            return;
        }
        if (node.isObject()) {
            for (Map.Entry<String, JsonNode> field : node.properties()) {
                if (highlights.size() >= MAX_HIGHLIGHTS) {
                    return;
                }
                String label = FIELD_LABELS.get(field.getKey());
                if (label != null && field.getValue().isValueNode()) {
                    String value = text(field.getValue());
                    String item = label + "=" + value;
                    if (seen.add(item)) {
                        highlights.add(item);
                    }
                }
                collectHighlights(field.getValue(), highlights, seen, depth + 1);
            }
            return;
        }
        if (node.isArray()) {
            for (JsonNode item : node) {
                collectHighlights(item, highlights, seen, depth + 1);
                if (highlights.size() >= MAX_HIGHLIGHTS) {
                    return;
                }
            }
        }
    }

    /** 组合工具描述和关键字段，证据为空时也明确告知用户证据已登记。 */
    private String buildSummary(String description, List<String> highlights) {
        StringBuilder result = new StringBuilder();
        if (description != null && !description.isBlank()) {
            result.append(description);
        }
        if (!highlights.isEmpty()) {
            if (result.length() > 0) {
                result.append("；");
            }
            result.append("关键字段：").append(String.join("；", highlights));
        }
        if (result.length() == 0) {
            result.append("工具结果已登记，可在任务详情中查看来源");
        }
        return truncate(result.toString(), MAX_SUMMARY_LENGTH);
    }

    /** 将内部来源类型转换成用户熟悉的来源名称。 */
    private String sourceLabel(String sourceType) {
        return switch (sourceType == null ? "" : sourceType) {
            case "LOG" -> "业务日志";
            case "METRIC" -> "监控指标";
            case "TRACE" -> "链路追踪日志";
            default -> "运行记录";
        };
    }

    /** 优先展示业务数据时间，没有业务时间时展示证据生成时间。 */
    private String observedAt(EvidenceEntity evidence) {
        LocalDateTime start = evidence.getDataStartTime();
        LocalDateTime end = evidence.getDataEndTime();
        if (start != null && end != null) {
            return TIME_FORMATTER.format(start) + " 至 " + TIME_FORMATTER.format(end);
        }
        if (start != null) {
            return TIME_FORMATTER.format(start);
        }
        return evidence.getCreatedAt() == null ? "时间未知" : TIME_FORMATTER.format(evidence.getCreatedAt());
    }

    /** 解析证据摘要；历史数据不是 JSON 时保留安全兜底文本。 */
    private JsonNode parse(String summary) {
        if (summary == null || summary.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(summary);
        } catch (JacksonException exception) {
            return null;
        }
    }

    /** 读取并裁剪单个字段，避免异常长日志字段撑大回答。 */
    private String text(JsonNode node) {
        if (node == null || !node.isValueNode()) {
            return "";
        }
        return truncate(node.asText(), MAX_FIELD_LENGTH);
    }

    private String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value == null ? "" : value;
        }
        return value.substring(0, maxLength - 1) + "…";
    }
}
