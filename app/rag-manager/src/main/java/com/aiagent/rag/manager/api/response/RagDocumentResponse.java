package com.aiagent.rag.manager.api.response;

import lombok.Getter;

/** 管理端文档响应。 */
@Getter
public class RagDocumentResponse {

    private String documentId;
    private String knowledgeBaseId;
    private String title;
    private String content;
    private String sourceUri;
    private int documentVersion;
    private String status;
    private int chunkCount;
    private String chunkStrategyVersion;
    private String embeddingModel;
    private String contentHash;
    private String createdAt;
    private String updatedAt;
}
