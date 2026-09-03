package com.aiagent.rag.service.service;

import com.aiagent.rag.service.config.properties.AppProperties.RagIngestionProperties;
import com.aiagent.rag.service.api.request.RagDocumentIngestRequest;
import com.aiagent.rag.service.api.response.RagDocumentIngestResponse;
import com.aiagent.rag.service.exception.RagDocumentLimitExceededException;
import com.aiagent.rag.service.model.KnowledgeBaseSummary;
import com.aiagent.rag.service.model.KnowledgeDocument;
import com.aiagent.rag.service.model.RetrievedChunk;
import com.aiagent.rag.service.repository.KnowledgeDocumentStore;
import com.aiagent.rag.service.repository.KnowledgeSearchStore;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import org.springframework.stereotype.Service;
/** 管理端文档 CRUD 编排，统一维护原文元数据和 ES Chunk 生命周期。 */
@Service
public class RagDocumentManagementService {

    private static final String INDEXING = "INDEXING";
    private static final String READY = "READY";
    private static final String FAILED = "FAILED";

    private final KnowledgeDocumentStore documentStore;
    private final KnowledgeSearchStore searchStore;
    private final KnowledgeIndexingService indexingService;
    private final RagIngestionProperties ingestionProperties;

    public RagDocumentManagementService(KnowledgeDocumentStore documentStore, KnowledgeSearchStore searchStore,
        KnowledgeIndexingService indexingService, RagIngestionProperties ingestionProperties) {
        this.documentStore = documentStore;
        this.searchStore = searchStore;
        this.indexingService = indexingService;
        this.ingestionProperties = ingestionProperties;
    }

    public List<KnowledgeDocument> list(String knowledgeBaseId) {
        validateKnowledgeBaseId(knowledgeBaseId);
        return documentStore.list(knowledgeBaseId).stream()
            .map(KnowledgeDocument::withoutContent).toList();
    }

    /** 查询可用知识库，供管理端选择检索和文档管理范围。 */
    public List<KnowledgeBaseSummary> listKnowledgeBases() {
        return documentStore.listKnowledgeBases();
    }

    public KnowledgeDocument get(String knowledgeBaseId, String documentId) {
        validateIds(knowledgeBaseId, documentId);
        return documentStore.get(knowledgeBaseId, documentId);
    }

    /** 执行步骤：1、保存 INDEXING 元数据；2、完成分块和向量入库；
     * 3、清理旧版本并标记 READY。
     */
    public RagDocumentIngestResponse save(RagDocumentIngestRequest request) {
        validateRequest(request);
        String now = Instant.now().toString();
        KnowledgeDocument indexingDocument = document(request, INDEXING, 0, now, now);
        try {
            documentStore.upsert(indexingDocument);
            RagDocumentIngestResponse response = indexingService.index(request);
            documentStore.upsert(document(request, READY, response.getChunkCount(), now,
                Instant.now().toString()));
            return response;
        } catch (RuntimeException exception) {
            saveFailedDocumentStatus(request, now, exception);
            throw exception;
        }
    }

    public void delete(String knowledgeBaseId, String documentId) {
        validateIds(knowledgeBaseId, documentId);
        searchStore.deleteDocumentChunks(knowledgeBaseId, documentId);
        documentStore.delete(knowledgeBaseId, documentId);
    }

    public List<RetrievedChunk> listChunks(String knowledgeBaseId, String documentId) {
        validateIds(knowledgeBaseId, documentId);
        return searchStore.listDocumentChunks(knowledgeBaseId, documentId);
    }

    /** 记录失败状态但不覆盖原始索引异常，保证调用方能收到真正的失败原因。 */
    private void saveFailedDocumentStatus(RagDocumentIngestRequest request, String createdAt,
        RuntimeException originalException) {
        try {
            documentStore.upsert(document(request, FAILED, 0, createdAt, Instant.now().toString()));
        } catch (RuntimeException statusException) {
            originalException.addSuppressed(statusException);
        }
    }

    private KnowledgeDocument document(RagDocumentIngestRequest request, String status, int chunkCount,
        String createdAt, String updatedAt) {
        return new KnowledgeDocument(request.getDocumentId(), request.getKnowledgeBaseId(), request.getTitle(),
            request.getContent(), request.getSourceUri(), request.getDocumentVersion(), status, chunkCount,
            KnowledgeChunkingService.STRATEGY_VERSION, "BAAI/bge-large-zh-v1.5", sha256(request.getContent()),
            createdAt, updatedAt);
    }

    private void validateRequest(RagDocumentIngestRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("文档请求不能为空");
        }
        validateIds(request.getKnowledgeBaseId(), request.getDocumentId());
        if (blank(request.getTitle()) || blank(request.getContent())) {
            throw new IllegalArgumentException("title、content 不能为空");
        }
        validateContentSize(request.getContent());
        if (request.getDocumentVersion() < 1) {
            throw new IllegalArgumentException("documentVersion 必须大于 0");
        }
    }

    private void validateIds(String knowledgeBaseId, String documentId) {
        validateKnowledgeBaseId(knowledgeBaseId);
        if (blank(documentId)) {
            throw new IllegalArgumentException("documentId 不能为空");
        }
    }

    private void validateKnowledgeBaseId(String knowledgeBaseId) {
        if (blank(knowledgeBaseId)) {
            throw new IllegalArgumentException("knowledgeBaseId 不能为空");
        }
    }

    private boolean blank(String value) {
        return value == null || value.isBlank();
    }

    /** 1、按 UTF-8 字节计算正文大小；2、超过上限时在分块和模型调用前拒绝请求。 */
    private void validateContentSize(String content) {
        long contentBytes = content.getBytes(StandardCharsets.UTF_8).length;
        long maxBytes = ingestionProperties.getMaxContentSize().toBytes();
        if (contentBytes > maxBytes) {
            throw new RagDocumentLimitExceededException("文档正文超过允许的大小限制");
        }
    }

    private String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("JDK 缺少 SHA-256 算法", exception);
        }
    }
}
