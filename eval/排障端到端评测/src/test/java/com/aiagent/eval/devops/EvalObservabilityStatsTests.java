package com.aiagent.eval.devops;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 验证无观测面板报告使用真实样本汇总 Token、TTFT 和工具耗时。 */
class EvalObservabilityStatsTests {

    @Test
    void shouldAggregateObservabilityAndKeepMissingUsageVisible() {
        EvalTrace trace = new EvalTrace("task-2", "COMPLETED", "RESOLVED", "完成", "", "",
            List.of(model("task-1", 1, 100, 20, 120, 200L),
                model("task-2", 1, null, null, null, null)),
            List.of(tool("log", "SUCCEEDED", 100L), tool("trace", "TIMEOUT", 900L)),
            List.of(), List.of(), List.of("完成"),
            List.of(new EvalTrace.TurnObservation("task-1", 100L, 1000L),
                new EvalTrace.TurnObservation("task-2", 300L, 2000L)));

        EvalObservabilityStats stats = EvalObservabilityStats.from(List.of(trace));

        assertThat(stats.getFirstToken().getP95Ms()).isEqualTo(300L);
        assertThat(stats.getModel().getUsageAvailableCount()).isEqualTo(1);
        assertThat(stats.getModel().getUsageMissingCount()).isEqualTo(1);
        assertThat(stats.getModel().getTotalTokens()).isEqualTo(120L);
        assertThat(stats.getTool().getCallCount()).isEqualTo(2);
        assertThat(stats.getTool().getFailedCount()).isEqualTo(1);
        assertThat(stats.getTool().getDuration().getP95Ms()).isEqualTo(900L);
    }

    private EvalTrace.ModelCall model(String taskId, int round, Integer input,
        Integer output, Integer total, Long firstTokenMs) {
        return new EvalTrace.ModelCall(taskId, round, total == null ? "UNAVAILABLE" : "PROVIDER",
            input, output, total, firstTokenMs, 500, "SUCCEEDED", "");
    }

    private EvalTrace.ToolCall tool(String name, String status, Long durationMs) {
        return new EvalTrace.ToolCall(1L, name + "-call", name, "{}", "结果", status,
            "", "", 1, durationMs);
    }
}
