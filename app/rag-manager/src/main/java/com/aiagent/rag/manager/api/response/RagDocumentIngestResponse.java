package com.aiagent.rag.manager.api.response;

import lombok.Getter;

/** 文档入库结果。 */
@Getter
public class RagDocumentIngestResponse {

    private String documentId;
    private int chunkCount;
    private String chunkStrategyVersion;
    private String embeddingModel;
}
