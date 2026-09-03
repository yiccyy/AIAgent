package com.aiagent.rag.service.api.request;

import java.util.LinkedHashMap;
import java.util.Map;
import lombok.Getter;

/**
 * RAG 测试检索请求。
 */
@Getter
public class RagSearchRequest {

    /** 用户自然语言检索问题。 */
    private String query;
    /** 要检索的知识库逻辑标识，不是用户 ID，用于隔离不同知识域或租户的数据。 */
    private String knowledgeBaseId;
    /** 请求方希望返回的最大结果数量。 */
    private Integer topK;
    /** 是否按服务级融合原始 RRF 排名和 Reranker 排名，仅服务入口检索使用。 */
    private boolean routeAwareRanking;
    /** 原始 RRF 排名在入口融合中的权重，取值范围为 0 到 1。 */
    private double routeRetrievalRankWeight = 0.5D;
    /** 预留的结构化过滤条件，当前测试实现不使用。 */
    private Map<String, String> filters = new LinkedHashMap<>();

    public void setQuery(String query) {
        this.query = query;
    }

    public void setKnowledgeBaseId(String knowledgeBaseId) {
        this.knowledgeBaseId = knowledgeBaseId;
    }

    public void setTopK(Integer topK) {
        this.topK = topK;
    }

    public void setRouteAwareRanking(boolean routeAwareRanking) {
        this.routeAwareRanking = routeAwareRanking;
    }

    public void setRouteRetrievalRankWeight(double routeRetrievalRankWeight) {
        this.routeRetrievalRankWeight = routeRetrievalRankWeight;
    }

    public void setFilters(Map<String, String> filters) {
        this.filters = filters == null ? new LinkedHashMap<>() : new LinkedHashMap<>(filters);
    }

}
