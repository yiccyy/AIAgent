package com.aiagent.agent.observability;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** 验证时间异常只进入监控，不改变调用方的时间值。 */
class TimeConsistencyMonitorTests {

    @Test
    void shouldRecordNegativeLargeAndBackwardEventMetrics() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        TimeConsistencyMonitor monitor = new TimeConsistencyMonitor(registry);
        Instant start = Instant.parse("2026-09-12T00:00:00Z");

        monitor.observeDuration("agent_task", start, start.minusSeconds(1));
        monitor.observeDuration("agent_task", start, start.plusSeconds(86401));
        monitor.observeEventOrder("agent_event", start, start.minusSeconds(1));

        assertThat(registry.counter("app.time.duration.negative", "scope", "agent_task").count())
            .isEqualTo(1);
        assertThat(registry.counter("app.time.duration.large", "scope", "agent_task").count())
            .isEqualTo(1);
        assertThat(registry.counter("app.time.event.order.backward", "scope", "agent_event").count())
            .isEqualTo(1);
    }
}
