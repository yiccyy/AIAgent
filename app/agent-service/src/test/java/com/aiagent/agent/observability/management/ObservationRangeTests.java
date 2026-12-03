package com.aiagent.agent.observability.management;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 固定查询窗口及枚举边界，拒绝无界查询和伪造 SQL 筛选。 */
class ObservationRangeTests {
    @Test
    void rangeUsesHalfOpenAbsoluteWindowAndServerTenant() {
        ObservationRange range = new ObservationRange(Map.of("from", "2026-01-01T00:00:00Z",
            "to", "2026-01-31T00:00:00Z", "size", "100", "mode", "PROBLEM"));

        assertThat(range.getFrom()).isEqualTo(Instant.parse("2026-01-01T00:00:00Z"));
        assertThat(range.parameters("可信租户")).containsEntry("tenant", "可信租户").containsEntry("size", 101);
        assertThat(range.getSize()).isEqualTo(100);
    }

    @ParameterizedTest
    @CsvSource({"size,0", "size,101", "size,-1", "size,abc", "mode,ADMIN", "status,SUCCEEDED",
        "outcome,ACCEPTED", "errorClass,unsafe-value", "errorClass,DROP TABLE"})
    void invalidBoundariesAndEnumsAreRejected(String key, String value) {
        Map<String, String> input = new HashMap<>(Map.of("from", "2026-01-01T00:00:00Z",
            "to", "2026-01-02T00:00:00Z"));
        input.put(key, value);

        assertThatThrownBy(() -> new ObservationRange(input))
            .isInstanceOfSatisfying(ObservationException.class,
                exception -> assertThat(exception.getCode()).isEqualTo("OBS_INVALID_REQUEST"));
    }

    @Test
    void excessiveReversedAndFutureWindowsAreRejected() {
        assertInvalid("2026-01-01T00:00:00Z", "2026-02-01T00:00:00Z");
        assertInvalid("2026-01-02T00:00:00Z", "2026-01-01T00:00:00Z");
        assertInvalid("2026-01-01T00:00:00Z", "2026-01-01T00:00:00Z");
        assertInvalid(Instant.now().toString(), Instant.now().plusSeconds(120).toString());
        assertInvalid("非法时间", "2026-01-01T00:00:00Z");
    }

    @Test
    void aggregateWindowMustHaveAtLeastOneHour() {
        assertInvalid("2026-01-01T00:00:00Z", "2026-01-01T00:59:59Z");
        assertThatCodeForMinimumWindow();
    }

    /** 一小时恰好是合法边界，防止修复下限时误伤标准筛选。 */
    private void assertThatCodeForMinimumWindow() {
        ObservationRange range = new ObservationRange(Map.of("from", "2026-01-01T00:00:00Z",
            "to", "2026-01-01T01:00:00Z"));
        assertThat(java.time.Duration.between(range.getFrom(), range.getTo())).isEqualTo(java.time.Duration.ofHours(1));
    }

    /** 所有时间错误对调用者保持统一参数错误，而不是运行时异常。 */
    private void assertInvalid(String from, String to) {
        assertThatThrownBy(() -> new ObservationRange(Map.of("from", from, "to", to)))
            .isInstanceOfSatisfying(ObservationException.class,
                exception -> assertThat(exception.getStatus()).isEqualTo(400));
    }
}
