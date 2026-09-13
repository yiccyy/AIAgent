package com.aiagent.agent.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Component;

/**
 * 记录时间体系异常，帮助发现时区误读、事件顺序倒退和数据库数据异常。
 *
 * <p>这里只做观测，不改变业务耗时结果；这样异常数据仍能被用户看到，
 * 同时避免监控组件为了“修正”数据而引入第二套时间语义。</p>
 */
@Component
public class TimeConsistencyMonitor {

    private static final long LARGE_DURATION_MILLIS = Duration.ofDays(1).toMillis();

    private final MeterRegistry meterRegistry;

    public TimeConsistencyMonitor(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    /** 观测一段绝对时间间隔，单独记录负值和异常长值。 */
    public void observeDuration(String scope, Instant start, Instant end) {
        if (start == null || end == null) {
            return;
        }
        long durationMillis = Duration.between(start, end).toMillis();
        if (durationMillis < 0) {
            counter("app.time.duration.negative", scope).increment();
        }
        if (durationMillis > LARGE_DURATION_MILLIS) {
            counter("app.time.duration.large", scope).increment();
        }
    }

    /** 观测事件时间是否按创建顺序推进，发现倒退时只报警不丢弃事件。 */
    public void observeEventOrder(String scope, Instant previous, Instant current) {
        if (previous != null && current != null && current.isBefore(previous)) {
            counter("app.time.event.order.backward", scope).increment();
        }
    }

    private Counter counter(String name, String scope) {
        return meterRegistry.counter(name, "scope", scope);
    }
}
