package com.aiagent.rag.service.api.response;

import lombok.Getter;

/**
 * 文档入库结果，便于管理端审计实际生成的 Chunk 数量。
 */
@Getter
public class RagDocumentIngestResponse {

    private final String documentId;
    private final int chunkCount;
    private final String chunkStrategyVersion;
    private final String embeddingModel;

    public RagDocumentIngestResponse(String documentId, int chunkCount, String chunkStrategyVersion,
        String embeddingModel) {
        this.documentId = documentId;
        this.chunkCount = chunkCount;
        this.chunkStrategyVersion = chunkStrategyVersion;
        this.embeddingModel = embeddingModel;
    }
}
