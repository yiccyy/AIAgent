package com.aiagent.mcp.tool.validation;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** 排障工具公共参数校验，保证直接调用工具时也不依赖 Schema 校验。 */
public final class DevopsToolValidation {

    private static final Pattern LOG_TIME_PATTERN = Pattern.compile(
        "^(now|now-\\d+[mhd]|\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2})$");
    private static final Pattern MONI_TIME_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}$");
    private static final Set<String> ENVS = Set.of("uat", "pre", "prod");
    private static final Set<String> ZONES = Set.of("sh001", "sh004");

    private DevopsToolValidation() {
    }

    /** 校验必填文本并返回去除首尾空格后的值，避免下游按空白标识查询。 */
    public static String requiredText(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " 不能为空");
        }
        return value.trim();
    }

    /** 校验可选环境并使用小写规范值。 */
    public static String env(String value, String defaultValue) {
        String normalized = value == null || value.isBlank() ? defaultValue : value.trim().toLowerCase(Locale.ROOT);
        if (!ENVS.contains(normalized)) {
            throw new IllegalArgumentException("env 仅支持 uat、pre、prod");
        }
        return normalized;
    }

    /** 校验机房标识并使用小写规范值。 */
    public static String zone(String value, String defaultValue) {
        String normalized = value == null || value.isBlank() ? defaultValue : value.trim().toLowerCase(Locale.ROOT);
        if (!ZONES.contains(normalized)) {
            throw new IllegalArgumentException("zone 仅支持 sh001、sh004");
        }
        return normalized;
    }

    /** 校验日志时间语法；真正的时间先后关系由下游平台或时间工具负责。 */
    public static String logTime(String value, String fieldName) {
        String normalized = requiredText(value, fieldName);
        if (!LOG_TIME_PATTERN.matcher(normalized).matches()) {
            throw new IllegalArgumentException(fieldName + " 格式必须是 now、now-15m 或 yyyy-MM-dd HH:mm:ss");
        }
        return normalized;
    }

    /** 校验 Moni 使用的分钟级时间格式。 */
    public static String moniTime(String value, String fieldName) {
        String normalized = requiredText(value, fieldName);
        if (!MONI_TIME_PATTERN.matcher(normalized).matches()) {
            throw new IllegalArgumentException(fieldName + " 格式必须是 yyyy-MM-dd HH:mm");
        }
        return normalized;
    }

    /** 校验分页范围，避免 Integer 溢出或平台拒绝。 */
    public static int page(Integer value, String fieldName, int defaultValue, int maxValue) {
        int normalized = value == null ? defaultValue : value;
        if (normalized < 1 || normalized > maxValue) {
            throw new IllegalArgumentException(fieldName + " 必须在 1 到 " + maxValue + " 之间");
        }
        return normalized;
    }

    /** 校验集合字段中的每一项，防止空值进入下游查询条件。 */
    public static List<String> textList(Collection<String> values, String fieldName, int maxSize) {
        if (values == null) {
            return List.of();
        }
        if (values.size() > maxSize) {
            throw new IllegalArgumentException(fieldName + " 最多支持 " + maxSize + " 项");
        }
        return values.stream().map(value -> requiredText(value, fieldName)).toList();
    }
}
