package com.aiagent.agent.observability.management;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import lombok.Getter;

/** 统一半开时间窗口、筛选与分页边界，避免各接口统计口径漂移。 */
@Getter
public class ObservationRange {
    private final Instant from;
    private final Instant to;
    private final String mode;
    private final int size;
    private final String status;
    private final String outcome;
    private final String errorClass;
    private final String source;
    private final String sourceStatus;
    private final String timeField;
    private final String toolName;
    private final boolean executionOnly;

    /** 装配本组件需要的可信配置与数据访问依赖。 */
    public ObservationRange(Map<String, String> input) {
        try {
            to = input.containsKey("to") ? Instant.parse(input.get("to")) : Instant.now();
            from = input.containsKey("from") ? Instant.parse(input.get("from")) : to.minus(Duration.ofDays(1));
            mode = input.getOrDefault("mode", "ALL");
            size = Integer.parseInt(input.getOrDefault("size", "20"));
            status = input.getOrDefault("status", "");
            outcome = input.getOrDefault("outcome", "");
            errorClass = input.getOrDefault("errorClass", "");
            source = input.getOrDefault("source", "TASK");
            sourceStatus = input.getOrDefault("sourceStatus", "");
            timeField = input.getOrDefault("timeField", "STARTED_AT");
            toolName = input.getOrDefault("toolName", "");
            String execution = input.getOrDefault("executionOnly", "false");
            if (!Set.of("true", "false").contains(execution)) {
                throw ObservationException.invalid("实际执行筛选必须为true或false");
            }
            executionOnly = Boolean.parseBoolean(execution);
            validate();
        } catch (IllegalArgumentException | java.time.DateTimeException exception) {
            throw ObservationException.invalid("时间范围或筛选参数不合法");
        }
    }

    /** 参数只用于绑定值，SQL 中的字段和排序全部来自固定定义。 */
    public Map<String, Object> parameters(String tenant) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("tenant", tenant);
        result.put("from", Timestamp.from(from));
        result.put("to", Timestamp.from(to));
        result.put("mode", mode);
        result.put("size", size + 1);
        result.put("sourceStatus", sourceStatus);
        result.put("toolName", toolName);
        result.put("executionOnly", executionOnly);
        if (!status.isEmpty()) {
            result.put("status", status);
        }
        if (!outcome.isEmpty()) {
            result.put("outcome", outcome);
        }
        if (!errorClass.isEmpty()) {
            result.put("errorClass", errorClass);
        }
        return result;
    }

    /** 返回规范绝对窗口，供前端保持跨页面一致。 */
    public Map<String, Object> view() {
        return Map.of("from", from.toString(), "to", to.toString(), "mode", mode,
            "source", source, "sourceStatus", sourceStatus, "timeField", timeField, "toolName", toolName,
            "executionOnly", executionOnly);
    }

    /** 把租户、资源和全部筛选绑定到游标，拒绝跨范围复用。 */
    public String fingerprint(String tenant, String resource) {
        return ObservationCrypto.hash(tenant + "|" + resource + "|" + from + "|" + to + "|" + mode
            + "|" + status + "|" + outcome + "|" + errorClass + "|" + size
            + "|" + source + "|" + sourceStatus + "|" + timeField + "|" + toolName + "|" + executionOnly);
    }

    /** 查询最长三十天，列表至多一百项，拒绝未知枚举而非忽略筛选。 */
    private void validate() {
        validateSource();
        if (!from.isBefore(to) || Duration.between(from, to).compareTo(Duration.ofHours(1)) < 0
            || Duration.between(from, to).compareTo(Duration.ofDays(30)) > 0
            || to.isAfter(Instant.now().plusSeconds(60)) || size < 1 || size > 100
            || !Set.of("ALL", "KNOWLEDGE", "PROBLEM").contains(mode)) {
            throw ObservationException.invalid("查询范围为一小时到三十天，每页最多一百项");
        }
        if (!status.isEmpty() && !Set.of("RUNNING", "COMPLETED", "FAILED", "CANCELLED", "INTERRUPTED")
            .contains(status)) {
            throw ObservationException.invalid("不支持的任务状态");
        }
        if (!outcome.isEmpty() && !Set.of("CONTINUE", "NEED_USER_CONFIRMATION", "RESOLVED", "UNABLE_TO_CONFIRM")
            .contains(outcome)) {
            throw ObservationException.invalid("不支持的任务结果");
        }
        if (!errorClass.isEmpty() && !errorClass.matches("[A-Z0-9_]{1,64}")) {
            throw ObservationException.invalid("不支持的错误分类");
        }
    }

    /** 调用来源与状态成对校验，SQL只能从固定字段和状态集合中选择。 */
    private void validateSource() {
        if (!Set.of("TASK", "MODEL", "TOOL").contains(source)
            || !Set.of("STARTED_AT", "COMPLETED_AT").contains(timeField)) {
            throw ObservationException.invalid("不支持的调用来源或时间口径");
        }
        if (executionOnly && !"TOOL".equals(source)) {
            throw ObservationException.invalid("实际执行筛选仅支持工具来源");
        }
        Set<String> statuses = "MODEL".equals(source)
            ? Set.of("RUNNING", "SUCCEEDED", "FAILED", "TIMEOUT", "CANCELLED", "UNKNOWN", "ABNORMAL")
            : Set.of("PENDING", "RUNNING", "SUCCEEDED", "FAILED", "TIMEOUT", "CANCELLED", "UNKNOWN", "REJECTED",
                "ABNORMAL");
        if ((!sourceStatus.isEmpty() && ("TASK".equals(source) || !statuses.contains(sourceStatus)))
            || (!toolName.isEmpty() && (!"TOOL".equals(source) || toolName.length() > 160
                || toolName.codePoints().anyMatch(Character::isISOControl)))) {
            throw ObservationException.invalid("调用状态或工具筛选不合法");
        }
    }
}
