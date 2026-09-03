package com.aiagent.rag.service.service;

import com.aiagent.rag.service.config.properties.AppProperties.SiliconFlowProperties;
import com.aiagent.rag.service.api.request.RagDocumentIngestRequest;
import com.aiagent.rag.service.api.response.RagDocumentIngestResponse;
import com.aiagent.rag.service.client.EmbeddingClient;
import com.aiagent.rag.service.model.KnowledgeChunk;
import com.aiagent.rag.service.model.KnowledgeChunkDraft;
import com.aiagent.rag.service.repository.KnowledgeSearchStore;

import java.util.List;
import java.util.stream.IntStream;
import org.springframework.stereotype.Service;
/**
 * 文档分块、Embedding 和 ES Bulk 入库编排服务。
 */
@Service
public class KnowledgeIndexingService {

    private final KnowledgeChunkingService chunkingService;
    private final EmbeddingClient embeddingClient;
    private final KnowledgeSearchStore searchStore;
    private final SiliconFlowProperties siliconFlowProperties;

    public KnowledgeIndexingService(KnowledgeChunkingService chunkingService, EmbeddingClient embeddingClient,
        KnowledgeSearchStore searchStore, SiliconFlowProperties siliconFlowProperties) {
        this.chunkingService = chunkingService;
        this.embeddingClient = embeddingClient;
        this.searchStore = searchStore;
        this.siliconFlowProperties = siliconFlowProperties;
    }

    /** 将文档转换为向量分片并批量写入搜索引擎，保证分片和向量数量严格对应。
     *
     * 执行步骤：1、按结构策略生成 Chunk；2、按 Embedding 批次顺序调用模型；
     * 3、校验向量数量和维度；4、以不可重复的 Chunk ID 批量写入 ES。
     */
    public RagDocumentIngestResponse index(RagDocumentIngestRequest request) {
        List<KnowledgeChunkDraft> drafts = chunkingService.chunk(request);
        int batchSize = Math.max(1, siliconFlowProperties.getEmbeddingBatchSize());
        int chunkCount = 0;
        for (int start = 0; start < drafts.size(); start += batchSize) {
            int end = Math.min(start + batchSize, drafts.size());
            chunkCount += embedAndPersistBatch(drafts.subList(start, end));
        }
        searchStore.deleteObsoleteDocumentChunks(request.getKnowledgeBaseId(), request.getDocumentId(),
            request.getDocumentVersion());
        return new RagDocumentIngestResponse(request.getDocumentId(), chunkCount,
            KnowledgeChunkingService.STRATEGY_VERSION, siliconFlowProperties.getEmbeddingModel());
    }

    private int embedAndPersistBatch(List<KnowledgeChunkDraft> drafts) {
        List<String> texts = drafts.stream().map(KnowledgeChunkDraft::getRetrievalContent).toList();
        List<List<Float>> vectors = embeddingClient.embed(texts);
        validateVectors(drafts, vectors);
        List<KnowledgeChunk> chunks = IntStream.range(0, drafts.size())
            .mapToObj(index -> drafts.get(index).withEmbedding(vectors.get(index)))
            .toList();
        searchStore.upsert(chunks);
        return chunks.size();
    }

    private void validateVectors(List<KnowledgeChunkDraft> drafts, List<List<Float>> vectors) {
        if (vectors == null || vectors.size() != drafts.size()) {
            throw new IllegalStateException("Embedding 返回数量与 Chunk 数量不一致");
        }
        if (vectors.stream().anyMatch(vector -> vector == null || vector.size() != 1024)) {
            throw new IllegalStateException("Embedding 返回向量必须是 1024 维");
        }
    }
}
