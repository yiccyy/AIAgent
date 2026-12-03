package com.aiagent.agent.observability.management;

import java.util.LinkedHashMap;
import java.util.Map;

/** 总览、工具排名和任务摘要复用同一执行口径，预检终态不冒充实际调用。 */
final class ObservationToolSummary {
    static final String TERMINAL = "x.status IN ('SUCCEEDED','FAILED','TIMEOUT','CANCELLED','UNKNOWN','REJECTED')";
    static final String EXECUTED = "x.started_at IS NOT NULL AND " + TERMINAL;
    static final String PROJECTION = "COUNT(*) AS callCount,SUM(x.status='SUCCEEDED') AS succeededCount,"
        + "SUM(" + TERMINAL + " AND x.status<>'SUCCEEDED') AS nonSuccessCount,"
        + "SUM(" + EXECUTED + ") AS executionCount,"
        + "SUM(" + EXECUTED + " AND x.status='SUCCEEDED') AS executionSucceeded,"
        + "SUM(" + TERMINAL + " AND x.started_at IS NULL "
        + "AND x.status NOT IN ('REJECTED','CANCELLED')) AS missingExecutionCount,"
        + "SUM(x.status='UNKNOWN') AS unknownCount";

    private ObservationToolSummary() { }

    /** 1、只用已执行终态作分母；2、保留UNKNOWN；3、缺执行起点单列缺口，不伪造零成功率。 */
    static Map<String, Object> rate(Map<String, Object> row) {
        long count = number(row, "executionCount");
        long missing = number(row, "missingExecutionCount");
        Map<String, Object> result = ObservationViews.ratio(number(row, "executionSucceeded"), count);
        result.put("missingCount", missing);
        if (missing > 0 || number(row, "unknownCount") > 0) {
            result.put("state", "PARTIAL");
        }
        return result;
    }

    /** 任务调用计数覆盖全部状态，非成功只包含终态，不把运行中归为失败。 */
    static Map<String, Object> view(Map<String, Object> row, boolean partial) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("callCount", number(row, "callCount"));
        result.put("succeededCount", number(row, "succeededCount"));
        result.put("nonSuccessCount", number(row, "nonSuccessCount"));
        Map<String, Object> rate = rate(row);
        if (partial) {
            rate.put("state", "PARTIAL");
        }
        result.put("executionSuccessRate", rate);
        return result;
    }

    /** 来源不可用时计数和成功率均未知，避免失败查询返回真实零。 */
    static Map<String, Object> unavailable() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("callCount", null);
        result.put("succeededCount", null);
        result.put("nonSuccessCount", null);
        result.put("executionSuccessRate", ObservationViews.metric(null, "ratio", "UNAVAILABLE", 0, 0));
        return result;
    }

    /** 空SUM仅在计数公式中作为零，指标空值由展示规则另行处理。 */
    static long number(Map<String, Object> row, String key) {
        return row.get(key) instanceof Number number ? number.longValue() : 0;
    }
}
