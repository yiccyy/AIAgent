package com.aiagent.rag.service.model;

import java.util.List;
import lombok.Getter;

/**
 * RAG 文档元数据和原文，管理端通过该对象完成文档 CRUD 和预览。
 */
@Getter
public class KnowledgeDocument {

    private final String documentId;
    private final String knowledgeBaseId;
    private final String title;
    private final String content;
    private final String sourceUri;
    private final int documentVersion;
    private final String status;
    private final int chunkCount;
    private final String chunkStrategyVersion;
    private final String embeddingModel;
    private final String contentHash;
    private final String createdAt;
    private final String updatedAt;

    public KnowledgeDocument(String documentId, String knowledgeBaseId, String title, String content,
        String sourceUri, int documentVersion, String status, int chunkCount, String chunkStrategyVersion,
        String embeddingModel, String contentHash, String createdAt, String updatedAt) {
        this.documentId = documentId;
        this.knowledgeBaseId = knowledgeBaseId;
        this.title = title;
        this.content = content;
        this.sourceUri = sourceUri;
        this.documentVersion = documentVersion;
        this.status = status;
        this.chunkCount = chunkCount;
        this.chunkStrategyVersion = chunkStrategyVersion;
        this.embeddingModel = embeddingModel;
        this.contentHash = contentHash;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    /** 返回管理端文档列表所需的轻量视图，避免列表接口重复传输原文。 */
    public KnowledgeDocument withoutContent() {
        return new KnowledgeDocument(documentId, knowledgeBaseId, title, "", sourceUri, documentVersion,
            status, chunkCount, chunkStrategyVersion, embeddingModel, contentHash, createdAt, updatedAt);
    }
}
