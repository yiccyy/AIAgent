package com.aiagent.rag.service.repository;

import com.aiagent.rag.service.model.KnowledgeBaseSummary;
import com.aiagent.rag.service.model.KnowledgeDocument;

import java.util.List;

/** RAG 文档元数据和原文的持久化边界。 */
public interface KnowledgeDocumentStore {

    /** 新增或覆盖一个文档版本。 */
    void upsert(KnowledgeDocument document);

    /** 查询知识库下的文档列表。 */
    List<KnowledgeDocument> list(String knowledgeBaseId);

    /** 查询当前文档索引中实际存在的知识库及文档数量。 */
    List<KnowledgeBaseSummary> listKnowledgeBases();

    /** 查询一个文档的完整原文。 */
    KnowledgeDocument get(String knowledgeBaseId, String documentId);

    /** 按文档标识批量查询完整原文，避免入口候选组装产生逐条查询。 */
    List<KnowledgeDocument> getByIds(String knowledgeBaseId, List<String> documentIds);

    /** 删除文档元数据。 */
    void delete(String knowledgeBaseId, String documentId);
}
