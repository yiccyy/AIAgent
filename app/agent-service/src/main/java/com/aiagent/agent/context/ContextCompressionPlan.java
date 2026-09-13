package com.aiagent.agent.context;

import java.util.List;

/** 一次模型请求的上下文压缩计划，只描述决策，不直接执行转换。 */
public final class ContextCompressionPlan {

    private final int estimatedTokens;
    private final int maxContextTokens;
    private final List<ContextCompressionStage> stages;

    public ContextCompressionPlan(int estimatedTokens, int maxContextTokens,
        List<ContextCompressionStage> stages) {
        this.estimatedTokens = estimatedTokens;
        this.maxContextTokens = maxContextTokens;
        this.stages = List.copyOf(stages == null ? List.of() : stages);
    }

    public int estimatedTokens() {
        return estimatedTokens;
    }

    public int maxContextTokens() {
        return maxContextTokens;
    }

    public List<ContextCompressionStage> stages() {
        return stages;
    }

    /** 判断本次请求是否已经需要压缩。 */
    public boolean requiresCompression() {
        return !stages.isEmpty();
    }
}
