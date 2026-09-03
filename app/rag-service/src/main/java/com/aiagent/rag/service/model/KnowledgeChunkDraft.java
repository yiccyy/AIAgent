package com.aiagent.rag.service.model;

import java.util.List;
import java.util.Map;
import lombok.Getter;

/**
 * 分块阶段产物，尚未生成 Embedding。
 */
@Getter
public class KnowledgeChunkDraft {

    private final String chunkId;
    private final String documentId;
    private final String knowledgeBaseId;
    private final int documentVersion;
    private final String title;
    private final String content;
    private final String retrievalContent;
    private final List<String> headingPath;
    private final Map<String, Object> location;
    private final List<String> searchTerms;
    private final int chunkIndex;
    private final String chunkStrategyVersion;
    private final String contentHash;
    private final String embeddingModel;

    public KnowledgeChunkDraft(String chunkId, String documentId, String knowledgeBaseId, int documentVersion,
        String title,
        String content, String retrievalContent, List<String> headingPath, Map<String, Object> location,
        List<String> searchTerms, int chunkIndex, String chunkStrategyVersion, String contentHash,
        String embeddingModel) {
        this.chunkId = chunkId;
        this.documentId = documentId;
        this.knowledgeBaseId = knowledgeBaseId;
        this.documentVersion = documentVersion;
        this.title = title;
        this.content = content;
        this.retrievalContent = retrievalContent;
        this.headingPath = List.copyOf(headingPath);
        this.location = Map.copyOf(location);
        this.searchTerms = List.copyOf(searchTerms);
        this.chunkIndex = chunkIndex;
        this.chunkStrategyVersion = chunkStrategyVersion;
        this.contentHash = contentHash;
        this.embeddingModel = embeddingModel;
    }

    /** 使用模型返回的向量构造最终知识片段。 */
    public KnowledgeChunk withEmbedding(List<Float> embedding) {
        return new KnowledgeChunk(chunkId, documentId, knowledgeBaseId, documentVersion, title, content,
            retrievalContent,
            headingPath, location, searchTerms, chunkIndex, chunkStrategyVersion, contentHash,
            embeddingModel, embedding);
    }
}
