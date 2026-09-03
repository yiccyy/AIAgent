package com.aiagent.rag.service.api.response;

import com.aiagent.rag.service.model.KnowledgeDocument;

import lombok.Getter;

/** 管理端文档响应，列表响应默认不携带原文。 */
@Getter
public class RagDocumentResponse {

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

    private RagDocumentResponse(KnowledgeDocument document, boolean includeContent) {
        this.documentId = document.getDocumentId();
        this.knowledgeBaseId = document.getKnowledgeBaseId();
        this.title = document.getTitle();
        this.content = includeContent ? document.getContent() : "";
        this.sourceUri = document.getSourceUri();
        this.documentVersion = document.getDocumentVersion();
        this.status = document.getStatus();
        this.chunkCount = document.getChunkCount();
        this.chunkStrategyVersion = document.getChunkStrategyVersion();
        this.embeddingModel = document.getEmbeddingModel();
        this.contentHash = document.getContentHash();
        this.createdAt = document.getCreatedAt();
        this.updatedAt = document.getUpdatedAt();
    }

    public static RagDocumentResponse summary(KnowledgeDocument document) {
        return new RagDocumentResponse(document, false);
    }

    public static RagDocumentResponse detail(KnowledgeDocument document) {
        return new RagDocumentResponse(document, true);
    }
}
