package com.aiagent.rag.service.model;

/**
 * 已被文档索引使用的知识库摘要。
 *
 * <p>当前知识库元数据尚未单独建表，因此先从文档索引聚合实际存在的知识库标识和
 * 文档数量。
 * </p>
 */
public class KnowledgeBaseSummary {

    /** 知识库逻辑标识，用于检索和文档管理隔离。 */
    private final String knowledgeBaseId;
    /** 当前知识库下的文档数量。 */
    private final long documentCount;

    public KnowledgeBaseSummary(String knowledgeBaseId, long documentCount) {
        this.knowledgeBaseId = knowledgeBaseId;
        this.documentCount = documentCount;
    }

    public String getKnowledgeBaseId() {
        return knowledgeBaseId;
    }

    public long getDocumentCount() {
        return documentCount;
    }
}
