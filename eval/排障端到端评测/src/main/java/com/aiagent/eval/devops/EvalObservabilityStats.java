package com.aiagent.eval.devops;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 汇总评测任务的用户侧耗时、模型用量和工具执行数据。 */
public final class EvalObservabilityStats {

    private final int turnCount;
    private final Distribution firstToken;
    private final Distribution endToEnd;
    private final ModelStats model;
    private final ToolStats tool;

    private EvalObservabilityStats(int turnCount, Distribution firstToken, Distribution endToEnd,
        ModelStats model, ToolStats tool) {
        this.turnCount = turnCount;
        this.firstToken = firstToken;
        this.endToEnd = endToEnd;
        this.model = model;
        this.tool = tool;
    }

    /** 1、展开所有任务轮次；2、分别聚合模型和工具；3、保留缺失样本数。 */
    public static EvalObservabilityStats from(List<EvalTrace> traces) {
        List<EvalTrace.TurnObservation> turns = traces.stream()
            .flatMap(trace -> trace.getTurnObservations().stream()).toList();
        List<EvalTrace.ModelCall> models = traces.stream()
            .flatMap(trace -> trace.getModelCalls().stream()).toList();
        List<EvalTrace.ToolCall> tools = traces.stream()
            .flatMap(trace -> trace.getToolCalls().stream()).toList();
        List<Long> firstTokenValues = turns.stream().map(EvalTrace.TurnObservation::getFirstTokenDurationMs)
            .filter(java.util.Objects::nonNull).toList();
        List<Long> totalValues = turns.stream().map(EvalTrace.TurnObservation::getTotalDurationMs).toList();
        return new EvalObservabilityStats(turns.size(), Distribution.from(firstTokenValues, turns.size()),
            Distribution.from(totalValues, turns.size()), ModelStats.from(models), ToolStats.from(tools));
    }

    public int getTurnCount() { return turnCount; }
    public Distribution getFirstToken() { return firstToken; }
    public Distribution getEndToEnd() { return endToEnd; }
    public ModelStats getModel() { return model; }
    public ToolStats getTool() { return tool; }

    /** 一组毫秒耗时分布；P95 使用最近秩，样本不足时不会插值制造不存在的数值。 */
    public static final class Distribution {
        private final int sampleCount;
        private final int missingCount;
        private final Long averageMs;
        private final Long p50Ms;
        private final Long p95Ms;
        private final Long maxMs;

        private Distribution(int sampleCount, int missingCount, Long averageMs,
            Long p50Ms, Long p95Ms, Long maxMs) {
            this.sampleCount = sampleCount;
            this.missingCount = missingCount;
            this.averageMs = averageMs;
            this.p50Ms = p50Ms;
            this.p95Ms = p95Ms;
            this.maxMs = maxMs;
        }

        private static Distribution from(List<Long> source, int expectedCount) {
            List<Long> values = source.stream().filter(java.util.Objects::nonNull).sorted().toList();
            if (values.isEmpty()) {
                return new Distribution(0, expectedCount, null, null, null, null);
            }
            long sum = values.stream().mapToLong(Long::longValue).sum();
            return new Distribution(values.size(), Math.max(0, expectedCount - values.size()),
                Math.round(sum * 1.0 / values.size()), percentile(values, 0.50),
                percentile(values, 0.95), values.get(values.size() - 1));
        }

        /** 最近秩百分位：ceil(N * P) 对应的观测值。 */
        private static long percentile(List<Long> sortedValues, double percentile) {
            int index = Math.max(0, (int) Math.ceil(sortedValues.size() * percentile) - 1);
            return sortedValues.get(index);
        }

        public int getSampleCount() { return sampleCount; }
        public int getMissingCount() { return missingCount; }
        public Long getAverageMs() { return averageMs; }
        public Long getP50Ms() { return p50Ms; }
        public Long getP95Ms() { return p95Ms; }
        public Long getMaxMs() { return maxMs; }
    }

    /** 模型调用次数、Token 总量和服务端模型耗时。 */
    public static final class ModelStats {
        private final int callCount;
        private final int succeededCount;
        private final int failedCount;
        private final int usageAvailableCount;
        private final int usageMissingCount;
        private final long promptTokens;
        private final long completionTokens;
        private final long totalTokens;
        private final Map<String, Integer> failureTypes;
        private final Distribution duration;
        private final Distribution firstToken;

        private ModelStats(List<EvalTrace.ModelCall> calls) {
            this.callCount = calls.size();
            this.succeededCount = (int) calls.stream().filter(call -> "SUCCEEDED".equals(call.getStatus())).count();
            this.failedCount = callCount - succeededCount;
            this.usageAvailableCount = (int) calls.stream().filter(EvalTrace.ModelCall::hasTokenUsage).count();
            this.usageMissingCount = callCount - usageAvailableCount;
            this.promptTokens = sumTokens(calls, "prompt");
            this.completionTokens = sumTokens(calls, "completion");
            this.totalTokens = sumTokens(calls, "total");
            this.failureTypes = failureTypes(calls);
            this.duration = Distribution.from(calls.stream().map(EvalTrace.ModelCall::getDurationMs).toList(),
                calls.size());
            this.firstToken = Distribution.from(calls.stream().map(EvalTrace.ModelCall::getFirstTokenDurationMs)
                .filter(java.util.Objects::nonNull).toList(), calls.size());
        }

        private static ModelStats from(List<EvalTrace.ModelCall> calls) { return new ModelStats(calls); }

        private static long sumTokens(List<EvalTrace.ModelCall> calls, String type) {
            return calls.stream().map(call -> switch (type) {
                case "prompt" -> call.getPromptTokens();
                case "completion" -> call.getCompletionTokens();
                default -> call.getTotalTokens();
            }).filter(java.util.Objects::nonNull).mapToLong(Integer::longValue).sum();
        }

        /** 按真实异常类型聚合失败次数，避免报告只显示笼统的任务内部错误。 */
        private static Map<String, Integer> failureTypes(List<EvalTrace.ModelCall> calls) {
            Map<String, Integer> result = new LinkedHashMap<>();
            calls.stream().filter(call -> !"SUCCEEDED".equals(call.getStatus()))
                .map(EvalTrace.ModelCall::getErrorType).filter(type -> type != null && !type.isBlank())
                .sorted().forEach(type -> result.merge(type, 1, Integer::sum));
            return Map.copyOf(result);
        }

        public int getCallCount() { return callCount; }
        public int getSucceededCount() { return succeededCount; }
        public int getFailedCount() { return failedCount; }
        public int getUsageAvailableCount() { return usageAvailableCount; }
        public int getUsageMissingCount() { return usageMissingCount; }
        public long getPromptTokens() { return promptTokens; }
        public long getCompletionTokens() { return completionTokens; }
        public long getTotalTokens() { return totalTokens; }
        public Map<String, Integer> getFailureTypes() { return failureTypes; }
        public Distribution getDuration() { return duration; }
        public Distribution getFirstToken() { return firstToken; }
    }

    /** 工具调用终态、尝试次数、耗时和名称维度拆分。 */
    public static final class ToolStats {
        private final int callCount;
        private final int succeededCount;
        private final int failedCount;
        private final int totalAttempts;
        private final long totalDurationMs;
        private final Distribution duration;
        private final List<ToolNameStats> byName;

        private ToolStats(List<EvalTrace.ToolCall> calls) {
            this.callCount = calls.size();
            this.succeededCount = (int) calls.stream().filter(call -> "SUCCEEDED".equals(call.getStatus())).count();
            this.failedCount = callCount - succeededCount;
            this.totalAttempts = calls.stream().mapToInt(EvalTrace.ToolCall::getAttempts).sum();
            List<Long> durations = calls.stream().map(EvalTrace.ToolCall::getDurationMillis)
                .filter(java.util.Objects::nonNull).toList();
            this.totalDurationMs = durations.stream().mapToLong(Long::longValue).sum();
            this.duration = Distribution.from(durations, calls.size());
            this.byName = groupByName(calls);
        }

        private static ToolStats from(List<EvalTrace.ToolCall> calls) { return new ToolStats(calls); }

        private static List<ToolNameStats> groupByName(List<EvalTrace.ToolCall> calls) {
            Map<String, List<EvalTrace.ToolCall>> grouped = new LinkedHashMap<>();
            calls.forEach(call -> grouped.computeIfAbsent(call.getToolName(), ignored -> new ArrayList<>()).add(call));
            return grouped.entrySet().stream().map(entry -> new ToolNameStats(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparing(ToolNameStats::getToolName)).toList();
        }

        public int getCallCount() { return callCount; }
        public int getSucceededCount() { return succeededCount; }
        public int getFailedCount() { return failedCount; }
        public int getTotalAttempts() { return totalAttempts; }
        public long getTotalDurationMs() { return totalDurationMs; }
        public Distribution getDuration() { return duration; }
        public List<ToolNameStats> getByName() { return byName; }
    }

    /** 单个工具名称维度的调用量和耗时。 */
    public static final class ToolNameStats {
        private final String toolName;
        private final int callCount;
        private final int succeededCount;
        private final Distribution duration;

        private ToolNameStats(String toolName, List<EvalTrace.ToolCall> calls) {
            this.toolName = toolName;
            this.callCount = calls.size();
            this.succeededCount = (int) calls.stream().filter(call -> "SUCCEEDED".equals(call.getStatus())).count();
            List<Long> durations = calls.stream().map(EvalTrace.ToolCall::getDurationMillis)
                .filter(java.util.Objects::nonNull).toList();
            this.duration = Distribution.from(durations, calls.size());
        }

        public String getToolName() { return toolName; }
        public int getCallCount() { return callCount; }
        public int getSucceededCount() { return succeededCount; }
        public Distribution getDuration() { return duration; }
    }
}
