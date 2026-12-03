package com.aiagent.agent.observability.management;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 管理响应只包含显式选择的脱敏字段，并统一空值、单位与时间。 */
public final class ObservationViews {
    private ObservationViews() { }

    /** 保留指标值、样本和缺口，水位由真实来源补充。 */
    public static Map<String, Object> metric(Object value, String unit, String state, long samples, long missing) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("value", value);
        result.put("unit", unit);
        result.put("state", state);
        result.put("sampleCount", samples);
        result.put("missingCount", missing);
        result.put("watermark", null);
        result.put("checkedAt", Instant.now().toString());
        result.put("numerator", null);
        result.put("denominator", null);
        result.put("method", "DATABASE");
        result.put("scope", "TENANT");
        return result;
    }

    /** 比率的分母为零时保持无样本，不能显示为真实百分之零。 */
    public static Map<String, Object> ratio(long numerator, long denominator) {
        Map<String, Object> result = metric(denominator == 0 ? null : (double) numerator / denominator,
            "ratio", denominator == 0 ? "NO_DATA" : "OK", denominator, 0);
        result.put("numerator", numerator);
        result.put("denominator", denominator);
        return result;
    }

    /** 逐行转换安全字段，统一数据库时间表达。 */
    public static List<Map<String, Object>> rows(List<Map<String, Object>> input) {
        return input.stream().map(ObservationViews::row).toList();
    }

    /** JDBC 的 UTC 时间转换为明确的绝对时刻，不使用具体地区时区。 */
    public static Map<String, Object> row(Map<String, Object> input) {
        Map<String, Object> result = new LinkedHashMap<>();
        input.forEach((name, value) -> result.put(name, utc(value)));
        return result;
    }

    /** MySQL 新驱动对 DATETIME 返回 LocalDateTime；库中约定 UTC，必须补全偏移以免浏览器误读。 */
    private static Object utc(Object value) {
        if (value instanceof Timestamp time) {
            return time.toInstant().toString();
        }
        if (value instanceof java.time.LocalDateTime time) {
            return time.toInstant(java.time.ZoneOffset.UTC).toString();
        }
        return value;
    }

    /** 返回有界条目和下一页游标，不暴露内部查询参数。 */
    public static Map<String, Object> page(List<Map<String, Object>> items, String cursor, String snapshot) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", rows(items));
        result.put("nextCursor", cursor);
        result.put("snapshotAt", snapshot);
        return result;
    }
}
