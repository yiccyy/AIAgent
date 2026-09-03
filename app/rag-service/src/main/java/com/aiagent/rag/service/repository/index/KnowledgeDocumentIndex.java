package com.aiagent.rag.service.repository.index;

import com.aiagent.rag.service.model.KnowledgeDocument;

import lombok.Getter;

/**
 * Elasticsearch 原始文档索引文档。
 *
 * <p>字段与 classpath:elasticsearch/rag-knowledge-document-template.json 保持一致，
 * 保存文档级元数据和原文；
 * 不承载 Chunk 级向量检索。</p>
 */
@Getter
public class KnowledgeDocumentIndex {

    /** 原始文档稳定唯一标识。 */
    private final String documentId;
    /** 所属知识库标识。 */
    private final String knowledgeBaseId;
    /** 文档标题。 */
    private final String title;
    /** 完整原始文档内容。 */
    private final String content;
    /** 原始文档来源地址或文件路径。 */
    private final String sourceUri;
    /** 文档版本号。 */
    private final int documentVersion;
    /** 文档处理状态。 */
    private final String status;
    /** 最近一次成功生成的 Chunk 数量。 */
    private final int chunkCount;
    /** 生成当前 Chunk 的分块策略版本。 */
    private final String chunkStrategyVersion;
    /** 当前文档 Chunk 使用的 embedding 模型。 */
    private final String embeddingModel;
    /** 完整原文内容哈希。 */
    private final String contentHash;
    /** 文档创建时间。 */
    private final String createdAt;
    /** 文档最近更新时间。 */
    private final String updatedAt;

    private KnowledgeDocumentIndex(KnowledgeDocument document) {
        this.documentId = document.getDocumentId();
        this.knowledgeBaseId = document.getKnowledgeBaseId();
        this.title = document.getTitle();
        this.content = document.getContent();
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

    /** 将领域文档转换为 ES 专用文档对象。 */
    public static KnowledgeDocumentIndex from(KnowledgeDocument document) {
        if (document == null) {
            throw new IllegalArgumentException("文档不能为空");
        }
        return new KnowledgeDocumentIndex(document);
    }
}
