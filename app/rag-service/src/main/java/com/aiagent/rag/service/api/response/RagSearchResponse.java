package com.aiagent.rag.service.api.response;

import java.util.List;
import lombok.Getter;

/**
 * RAG 测试检索响应。
 */
@Getter
public class RagSearchResponse {

    /** 原样回显的检索问题，便于链路审计。 */
    private String query;
    /** 实际检索的知识库逻辑标识。 */
    private String knowledgeBaseId;
    /** 按相关性排序后的知识片段。 */
    private List<RagSearchItem> items;

    public RagSearchResponse(String query, String knowledgeBaseId, List<RagSearchItem> items) {
        this.query = query;
        this.knowledgeBaseId = knowledgeBaseId;
        this.items = List.copyOf(items);
    }

}
