package com.aiagent.rag.service.repository;

import com.aiagent.rag.service.model.KnowledgeChunk;
import com.aiagent.rag.service.model.RetrievedChunk;

import java.util.List;
import java.util.Map;

/**
 * 知识片段存储和初步检索边界。
 */
public interface KnowledgeSearchStore {

    /** 批量写入或覆盖知识片段。 */
    void upsert(List<KnowledgeChunk> chunks);

    /** 使用 retrievalContent 执行 BM25 检索。 */
    List<RetrievedChunk> keywordSearch(String query, String knowledgeBaseId,
        Map<String, String> filters, int limit);

    /** 使用 embedding 执行 Dense KNN 检索。 */
    List<RetrievedChunk> denseSearch(List<Float> queryVector, String knowledgeBaseId,
        Map<String, String> filters, int limit);

    /** 删除文档指定版本之外的旧 Chunk，保证编辑后的索引不残留已删除内容。 */
    default void deleteObsoleteDocumentChunks(String knowledgeBaseId, String documentId,
        int currentVersion) {
    }

    /** 删除文档的全部 Chunk。 */
    default void deleteDocumentChunks(String knowledgeBaseId, String documentId) {
    }

    /** 查询文档的 Chunk，用于管理端预览。 */
    default List<RetrievedChunk> listDocumentChunks(String knowledgeBaseId, String documentId) {
        return List.of();
    }
}
