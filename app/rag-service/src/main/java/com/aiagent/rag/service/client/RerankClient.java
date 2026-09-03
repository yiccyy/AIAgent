package com.aiagent.rag.service.client;

import com.aiagent.rag.service.model.RerankScore;

import java.util.List;

/**
 * Reranker 模型调用边界。
 */
public interface RerankClient {

    /** 对候选文本排序，返回结果下标和相关性分数。 */
    List<RerankScore> rerank(String query, List<String> documents, int topK);
}
