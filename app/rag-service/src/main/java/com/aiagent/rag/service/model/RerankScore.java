package com.aiagent.rag.service.model;

import lombok.Getter;

/**
 * Reranker 返回的候选下标和相关性分数。
 */
@Getter
public class RerankScore {

    private final int index;
    private final double score;

    public RerankScore(int index, double score) {
        this.index = index;
        this.score = score;
    }
}
