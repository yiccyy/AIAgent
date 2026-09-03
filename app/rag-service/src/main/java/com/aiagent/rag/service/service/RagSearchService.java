package com.aiagent.rag.service.service;

import com.aiagent.rag.service.config.properties.AppProperties.RagRetrievalProperties;
import com.aiagent.rag.service.api.request.RagSearchRequest;
import com.aiagent.rag.service.api.response.RagSearchItem;
import com.aiagent.rag.service.api.response.RagSearchResponse;
import com.aiagent.rag.service.client.EmbeddingClient;
import com.aiagent.rag.service.client.RerankClient;
import com.aiagent.rag.service.config.executor.RagSearchExecutor;
import com.aiagent.rag.service.model.RerankScore;
import com.aiagent.rag.service.model.RetrievedChunk;
import com.aiagent.rag.service.repository.KnowledgeSearchStore;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
/**
 * RAG 混合检索服务。
 */
@Service
public class RagSearchService {

    private static final Logger LOGGER = LoggerFactory.getLogger(RagSearchService.class);
    private static final int MAX_TOP_K = 50;

    private final EmbeddingClient embeddingClient;
    private final RerankClient rerankClient;
    private final KnowledgeSearchStore searchStore;
    private final RagRetrievalProperties properties;
    private final RagSearchExecutor searchExecutor;

    public RagSearchService(EmbeddingClient embeddingClient, RerankClient rerankClient,
        KnowledgeSearchStore searchStore, RagRetrievalProperties properties, RagSearchExecutor searchExecutor) {
        this.embeddingClient = embeddingClient;
        this.rerankClient = rerankClient;
        this.searchStore = searchStore;
        this.properties = properties;
        this.searchExecutor = searchExecutor;
    }

    /** 执行混合检索并融合排序结果，为 MCP 工具返回稳定且带来源的知识片段。
     *
     * 执行步骤：1、校验查询边界；2、并行执行关键词召回和 Query Embedding；
     * 3、执行 Dense KNN；4、RRF 融合；5、Reranker 精排并返回原文。
     */
    public RagSearchResponse search(RagSearchRequest request) {
        validateRequest(request);
        int topK = normalizeTopK(request.getTopK());
        String queryTag = Integer.toHexString(request.getQuery().hashCode());
        RagSearchExecutor.ParallelResult<List<RetrievedChunk>, List<List<Float>>> firstStage =
            searchExecutor.execute(
                () -> searchStore.keywordSearch(request.getQuery(), request.getKnowledgeBaseId(),
                    request.getFilters(), properties.getCandidateSize()),
                () -> embeddingClient.embed(List.of(request.getQuery())));
        logStageCandidates(queryTag, "关键词召回", firstStage.first());
        List<Float> queryVector = firstEmbedding(firstStage.second());
        List<RetrievedChunk> denseResults = searchStore.denseSearch(queryVector, request.getKnowledgeBaseId(),
            request.getFilters(), properties.getCandidateSize());
        logStageCandidates(queryTag, "向量召回", denseResults);
        List<RetrievedChunk> candidates = fuseResults(firstStage.first(), denseResults);
        logStageCandidates(queryTag, "RRF融合", candidates);
        List<RetrievedChunk> retrievalCandidates = candidates;
        candidates = rerank(request.getQuery(), candidates, topK);
        if (request.isRouteAwareRanking()) {
            candidates = mergeRouteRanks(retrievalCandidates, candidates, request.getRouteRetrievalRankWeight());
        }
        logStageCandidates(queryTag, "Reranker精排", candidates);
        return toResponse(request, candidates, topK);
    }

    /** 在服务层融合两套排名，避免 Chunk 级内容相关性直接覆盖入口服务的原始召回证据。
     * 为什么这样做：入口服务需要保留召回阶段的路由信号。
     */
    private List<RetrievedChunk> mergeRouteRanks(List<RetrievedChunk> retrievalCandidates,
        List<RetrievedChunk> rerankedCandidates, double retrievalWeight) {
        validateRouteWeight(retrievalWeight);
        Map<String, Integer> retrievalRanks = firstDocumentRanks(retrievalCandidates);
        Map<String, Integer> rerankRanks = firstDocumentRanks(rerankedCandidates);
        return rerankedCandidates.stream()
            .sorted(Comparator.comparingDouble((RetrievedChunk candidate) -> routeRankScore(candidate, retrievalRanks,
                rerankRanks, retrievalWeight)).reversed())
            .toList();
    }

    /** 以文档为单位记录首次出现的排名，避免同一服务的多个 Chunk 重复影响入口排序。 */
    private Map<String, Integer> firstDocumentRanks(List<RetrievedChunk> candidates) {
        Map<String, Integer> ranks = new LinkedHashMap<>();
        for (int index = 0; index < candidates.size(); index++) {
            ranks.putIfAbsent(documentKey(candidates.get(index)), index + 1);
        }
        return ranks;
    }

    /** 使用倒数排名融合，避免不同模型分数的量纲和分布不一致。 */
    private double routeRankScore(RetrievedChunk candidate, Map<String, Integer> retrievalRanks,
        Map<String, Integer> rerankRanks, double retrievalWeight) {
        int retrievalRank = retrievalRanks.getOrDefault(documentKey(candidate), retrievalRanks.size() + 1);
        int rerankRank = rerankRanks.getOrDefault(documentKey(candidate), rerankRanks.size() + 1);
        return retrievalWeight / retrievalRank + (1.0D - retrievalWeight) / rerankRank;
    }

    private String documentKey(RetrievedChunk candidate) {
        return candidate.getDocumentId() == null || candidate.getDocumentId().isBlank()
            ? "chunk:" + candidate.getChunkId() : "document:" + candidate.getDocumentId();
    }

    private void validateRouteWeight(double retrievalWeight) {
        if (retrievalWeight < 0.0D || retrievalWeight > 1.0D) {
            throw new IllegalArgumentException("routeRetrievalRankWeight 必须在 0 到 1 之间");
        }
    }

    /**
     * 只输出候选身份和分数，便于定位目标服务在哪一阶段掉队。
     * 不记录完整用户问题正文，降低日志中的隐私暴露风险。
     */
    private void logStageCandidates(String queryTag, String stage, List<RetrievedChunk> candidates) {
        if (!LOGGER.isDebugEnabled()) {
            return;
        }
        String ranking = candidates.stream().map(this::candidateSummary).collect(Collectors.joining(" | "));
        LOGGER.debug("RAG阶段诊断 queryTag={}，stage={}，count={}，ranking={}", queryTag, stage,
            candidates.size(), ranking);
    }

    /** 使用稳定的文档、分片和分数标识，保留排查排序问题所需的最小信息。 */
    private String candidateSummary(RetrievedChunk candidate) {
        return candidate.getDocumentId() + "#" + candidate.getChunkId() + "(" + candidate.getScore() + ")";
    }

    private List<RetrievedChunk> rerank(String query, List<RetrievedChunk> candidates, int topK) {
        if (candidates.isEmpty()) {
            return List.of();
        }
        int candidateLimit = Math.min(properties.getRerankTopK(), candidates.size());
        List<RetrievedChunk> rerankCandidates = List.copyOf(candidates.subList(0, candidateLimit));
        List<String> documents = rerankCandidates.stream()
            .map(RetrievedChunk::getRetrievalContent)
            .toList();
        try {
            return applyRerankScores(rerankCandidates, rerankClient.rerank(query, documents, topK));
        } catch (RuntimeException exception) {
            LOGGER.warn("Reranker 调用失败，回退到 RRF 结果: {}", exception.getMessage());
            return rerankCandidates;
        }
    }

    private List<RetrievedChunk> applyRerankScores(List<RetrievedChunk> candidates, List<RerankScore> scores) {
        List<RetrievedChunk> result = new ArrayList<>();
        for (RerankScore score : scores) {
            if (score.getIndex() >= 0 && score.getIndex() < candidates.size()) {
                result.add(candidates.get(score.getIndex()).withScore(score.getScore()));
            }
        }
        return result.isEmpty() ? candidates : List.copyOf(result);
    }

    private List<RetrievedChunk> fuseResults(List<RetrievedChunk> keywordResults,
        List<RetrievedChunk> denseResults) {
        Map<String, RankedChunk> ranked = new LinkedHashMap<>();
        addRankedResults(ranked, keywordResults);
        addRankedResults(ranked, denseResults);
        return ranked.values().stream()
            .sorted(Comparator.comparingDouble(RankedChunk::getScore).reversed())
            .map(RankedChunk::getChunk)
            .toList();
    }

    private void addRankedResults(Map<String, RankedChunk> ranked, List<RetrievedChunk> results) {
        for (int index = 0; index < results.size(); index++) {
            RetrievedChunk chunk = results.get(index);
            RankedChunk current = ranked.get(chunk.getChunkId());
            double increment = 1.0D / (properties.getRrfK() + index + 1);
            if (current == null) {
                ranked.put(chunk.getChunkId(), new RankedChunk(chunk.withScore(increment), increment));
            } else {
                double score = current.getScore() + increment;
                ranked.put(chunk.getChunkId(), new RankedChunk(current.getChunk().withScore(score), score));
            }
        }
    }

    private RagSearchResponse toResponse(RagSearchRequest request, List<RetrievedChunk> candidates, int topK) {
        List<RagSearchItem> items = candidates.stream()
            .limit(topK)
            .map(chunk -> new RagSearchItem(chunk.getTitle(), chunk.getDocumentId(), chunk.getDocumentVersion(),
                chunk.getContent(), chunk.getSource(), chunk.getChunkId(), chunk.getScore(),
                chunk.getHeadingPath(), chunk.getLocation()))
            .toList();
        return new RagSearchResponse(request.getQuery(), request.getKnowledgeBaseId(), items);
    }

    private List<Float> firstEmbedding(List<List<Float>> embeddings) {
        if (embeddings == null || embeddings.size() != 1 || embeddings.get(0).size() != 1024) {
            throw new IllegalStateException("Embedding 服务返回的 Query 向量不是 1024 维");
        }
        return List.copyOf(embeddings.get(0));
    }

    private void validateRequest(RagSearchRequest request) {
        if (request == null || request.getQuery() == null || request.getQuery().isBlank()) {
            throw new IllegalArgumentException("query 不能为空");
        }
        if (request.getKnowledgeBaseId() == null || request.getKnowledgeBaseId().isBlank()) {
            throw new IllegalArgumentException("knowledgeBaseId 不能为空");
        }
        if (request.getTopK() != null && (request.getTopK() < 1 || request.getTopK() > MAX_TOP_K)) {
            throw new IllegalArgumentException("topK 必须在 1 到 50 之间");
        }
    }

    private int normalizeTopK(Integer topK) {
        return Math.min(topK == null ? properties.getTopK() : topK, MAX_TOP_K);
    }

    /** RRF 汇聚点的不可变候选结果，避免并行分支修改共享集合。 */
    private static class RankedChunk {

        private final RetrievedChunk chunk;
        private final double score;

        private RankedChunk(RetrievedChunk chunk, double score) {
            this.chunk = chunk;
            this.score = score;
        }

        private RetrievedChunk getChunk() {
            return chunk;
        }

        private double getScore() {
            return score;
        }
    }
}
