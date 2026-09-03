package com.aiagent.rag.service.api.response;

import java.util.List;
import lombok.Getter;

/**
 * 入口服务检索响应，明确区分必须优先排查的推荐入口和有序备用入口。
 */
@Getter
public class ServiceEntrySearchResponse {

    private final String query;
    private final String knowledgeBaseId;
    private final ServiceEntryCandidate recommendedService;
    private final List<ServiceEntryCandidate> fallbackServices;

    public ServiceEntrySearchResponse(String query, String knowledgeBaseId,
        List<ServiceEntryCandidate> candidates) {
        this.query = query;
        this.knowledgeBaseId = knowledgeBaseId;
        this.recommendedService = candidates.isEmpty() ? null : candidates.get(0);
        this.fallbackServices = candidates.size() <= 1
            ? List.of() : List.copyOf(candidates.subList(1, candidates.size()));
    }
}
