package com.aiagent.rag.service.repository.index;

import com.aiagent.rag.service.model.KnowledgeChunk;

import java.util.List;
import java.util.Map;
import lombok.Getter;

/**
 * Elasticsearch Chunk 索引文档。
 *
 * <p>字段与 classpath:elasticsearch/rag-knowledge-chunk-template.json 保持一致，避免使用 Map 拼装；
 * 业务模型变化时由编译器帮助发现转换遗漏。</p>
 */
@Getter
public class KnowledgeChunkIndex {

    /** Chunk 稳定唯一标识，同时作为 ES 文档 ID。 */
    private final String chunkId;
    /** 所属原始文档标识。 */
    private final String documentId;
    /** 所属知识库标识，用于检索隔离。 */
    private final String knowledgeBaseId;
    /** 原始文档版本号，用于清理旧版本 Chunk。 */
    private final int documentVersion;
    /** 原始文档标题。 */
    private final String title;
    /** 原始文档来源地址或文件路径。 */
    private final String sourceUri;
    /** 原始 Chunk 正文，只用于展示和提供给模型。 */
    private final String content;
    /** 包含文档和章节上下文的检索文本。 */
    private final String retrievalContent;
    /** Chunk 所属章节层级路径。 */
    private final List<String> headingPath;
    /** Chunk 在原文中的位置和来源信息。 */
    private final Map<String, Object> location;
    /** 错误码、类名、配置键等精确检索词。 */
    private final List<String> searchTerms;
    /** Chunk 在原文中的顺序。 */
    private final int chunkIndex;
    /** 当前使用的分块策略版本。 */
    private final String chunkStrategyVersion;
    /** 原始 Chunk 内容哈希。 */
    private final String contentHash;
    /** 生成 embedding 的模型名称。 */
    private final String embeddingModel;
    /** 基于 retrievalContent 生成的 1024 维向量。 */
    private final List<Float> embedding;

    private KnowledgeChunkIndex(KnowledgeChunk chunk) {
        this.chunkId = chunk.getChunkId();
        this.documentId = chunk.getDocumentId();
        this.knowledgeBaseId = chunk.getKnowledgeBaseId();
        this.documentVersion = chunk.getDocumentVersion();
        this.title = chunk.getTitle();
        this.sourceUri = readSourceUri(chunk);
        this.content = chunk.getContent();
        this.retrievalContent = chunk.getRetrievalContent();
        this.headingPath = chunk.getHeadingPath();
        this.location = chunk.getLocation();
        this.searchTerms = chunk.getSearchTerms();
        this.chunkIndex = chunk.getChunkIndex();
        this.chunkStrategyVersion = chunk.getChunkStrategyVersion();
        this.contentHash = chunk.getContentHash();
        this.embeddingModel = chunk.getEmbeddingModel();
        this.embedding = chunk.getEmbedding();
    }

    /** 将领域 Chunk 转换为 ES 专用文档对象。 */
    public static KnowledgeChunkIndex from(KnowledgeChunk chunk) {
        if (chunk == null) {
            throw new IllegalArgumentException("Chunk 不能为空");
        }
        return new KnowledgeChunkIndex(chunk);
    }

    private static String readSourceUri(KnowledgeChunk chunk) {
        Object sourceUri = chunk.getLocation().get("sourceUri");
        return sourceUri == null ? null : String.valueOf(sourceUri);
    }
}
