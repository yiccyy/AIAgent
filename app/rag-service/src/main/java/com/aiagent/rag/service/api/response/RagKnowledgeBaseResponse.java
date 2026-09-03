package com.aiagent.rag.service.api.response;

import com.aiagent.rag.service.model.KnowledgeBaseSummary;

import lombok.Getter;

/** 管理端可选择的知识库摘要。 */
@Getter
public class RagKnowledgeBaseResponse {

    /** 知识库逻辑标识。 */
    private final String knowledgeBaseId;
    /** 当前知识库中的文档数量。 */
    private final long documentCount;

    private RagKnowledgeBaseResponse(String knowledgeBaseId, long documentCount) {
        this.knowledgeBaseId = knowledgeBaseId;
        this.documentCount = documentCount;
    }

    public static RagKnowledgeBaseResponse from(KnowledgeBaseSummary summary) {
        return new RagKnowledgeBaseResponse(summary.getKnowledgeBaseId(), summary.getDocumentCount());
    }
}
