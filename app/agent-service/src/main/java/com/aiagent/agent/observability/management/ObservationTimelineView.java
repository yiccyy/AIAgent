package com.aiagent.agent.observability.management;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 将白名单SQL投影转换为节点，并明确旧记录的时间或关联缺口。 */
final class ObservationTimelineView {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, String> LABELS = Map.of(
        "CONTEXT_PREPARE", "上下文准备", "CONTEXT_COMPRESS", "上下文压缩",
        "KNOWLEDGE_SEARCH", "知识检索", "SERVICE_ENTRY_SEARCH", "服务入口检索");

    private ObservationTimelineView() { }

    /** 内部排序字段不进入响应，详情只接受SQL构造的安全元数据JSON。 */
    static Map<String, Object> node(Map<String, Object> source) {
        Map<String, Object> node = ObservationViews.row(source);
        node.remove("sortAt");
        node.remove("observedAt");
        Object details = node.remove("detailsJson");
        node.put("details", details == null ? Map.of() : JSON.readTree(details.toString()));
        String kind = node.get("kind").toString();
        node.put("label", LABELS.getOrDefault(kind, node.get("label").toString()));
        if (node.get("status") == null) {
            node.put("status", "UNKNOWN");
        }
        node.put("missingFields", missing(node));
        return node;
    }

    /** 运行中尚无结束不是缺失，已终态且没有真实端点才提示缺口。 */
    private static List<String> missing(Map<String, Object> node) {
        List<String> missing = new ArrayList<>();
        String status = node.get("status").toString();
        boolean active = List.of("PENDING", "RUNNING", "PLANNED").contains(status);
        boolean notExecuted = node.get("startedAt") == null
            && (List.of("PENDING", "PLANNED", "REJECTED").contains(status) || plannedOnlyBatch(node));
        if (node.get("startedAt") == null && !notExecuted && !"NOT_APPLICABLE".equals(status)) {
            missing.add("startedAt");
        }
        if (!active && node.get("completedAt") == null && !"NOT_APPLICABLE".equals(status)) {
            missing.add("completedAt");
        }
        if (("TOOL".equals(node.get("kind")) || "CONTEXT_COMPRESS".equals(node.get("kind"))
            || node.get("kind").toString().endsWith("SEARCH")) && node.get("parentId") == null) {
            missing.add("parentId");
        }
        return missing;
    }

    /** 全部成员预检结束但没有进入RUNNING是完整执行事实，不是丢失批次开始时间。 */
    private static boolean plannedOnlyBatch(Map<String, Object> node) {
        if (!"BATCH".equals(node.get("kind")) || node.get("completedAt") == null
            || !(node.get("details") instanceof JsonNode details)) {
            return false;
        }
        int planned = details.path("plannedCount").asInt(-1);
        return "RECORDED".equals(details.path("source").asText()) && details.hasNonNull("plannedAt")
            && planned >= 0 && planned == details.path("terminalCount").asInt(-1);
    }

    /** 采集有缺口时保留查询结果，但不能因查询成功而宣称记录完整。 */
    static List<Map<String, Object>> sources(boolean partial, String checkedAt) {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("source", "TASK_TIMELINE");
        source.put("state", partial ? "PARTIAL" : "OK");
        source.put("checkedAt", checkedAt);
        source.put("watermark", null);
        return List.of(source);
    }
}
