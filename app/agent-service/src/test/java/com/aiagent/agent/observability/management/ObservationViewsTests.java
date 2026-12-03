package com.aiagent.agent.observability.management;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** MySQL DATETIME 与旧 Timestamp 都代表已持久化 UTC，响应必须附明确偏移。 */
class ObservationViewsTests {
    @Test
    void mysqlLocalDatetimeAndTimestampShareSameAbsoluteRepresentation() {
        Instant expected = Instant.parse("2026-01-01T04:05:06.123456Z");
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("newDriver", LocalDateTime.of(2026, 1, 1, 4, 5, 6, 123456000));
        input.put("legacyDriver", Timestamp.from(expected));
        input.put("missing", null);
        input.put("label", "保持原值");

        Map<String, Object> result = ObservationViews.row(input);
        assertThat(result).containsEntry("newDriver", expected.toString())
            .containsEntry("legacyDriver", expected.toString()).containsEntry("missing", null)
            .containsEntry("label", "保持原值");
        assertThat(input.get("newDriver")).isInstanceOf(LocalDateTime.class);
    }
}
