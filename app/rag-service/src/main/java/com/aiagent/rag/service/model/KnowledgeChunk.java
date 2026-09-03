package com.aiagent.rag.service.model;

import java.util.List;
import java.util.Map;
import lombok.Getter;

/**
 * 已完成分块和检索文本构造的知识片段。
 */
@Getter
public class KnowledgeChunk {

    /** Chunk 稳定标识。 */
    private final String chunkId;
    /** 原始文档标识。 */
    private final String documentId;
    /** 知识库标识。 */
    private final String knowledgeBaseId;
    /** 文档版本，用于更新时清理旧版本 Chunk。 */
    private final int documentVersion;
    /** 文档标题。 */
    private final String title;
    /** 原始正文，最终提供给模型。 */
    private final String content;
    /** 带文档和章节上下文的检索文本。 */
    private final String retrievalContent;
    /** 章节层级路径。 */
    private final List<String> headingPath;
    /** 原文位置和来源信息。 */
    private final Map<String, Object> location;
    /** 错误码、类名、配置键等精确检索词。 */
    private final List<String> searchTerms;
    /** Chunk 在文档中的顺序。 */
    private final int chunkIndex;
    /** 分块策略版本。 */
    private final String chunkStrategyVersion;
    /** 原文内容哈希。 */
    private final String contentHash;
    /** Embedding 模型名称。 */
    private final String embeddingModel;
    /** 1024 维向量。 */
    private final List<Float> embedding;

    public KnowledgeChunk(String chunkId, String documentId, String knowledgeBaseId, int documentVersion,
        String title,
        String content, String retrievalContent, List<String> headingPath, Map<String, Object> location,
        List<String> searchTerms, int chunkIndex, String chunkStrategyVersion, String contentHash,
        String embeddingModel, List<Float> embedding) {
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
        this.embedding = embedding == null ? List.of() : List.copyOf(embedding);
    }
}
