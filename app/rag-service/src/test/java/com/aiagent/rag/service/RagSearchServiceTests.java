package com.aiagent.rag.service;

import com.aiagent.rag.service.config.properties.AppProperties.RagRetrievalProperties;
import com.aiagent.rag.service.api.request.RagSearchRequest;
import com.aiagent.rag.service.api.response.RagSearchItem;
import com.aiagent.rag.service.api.response.RagSearchResponse;
import com.aiagent.rag.service.client.EmbeddingClient;
import com.aiagent.rag.service.client.RerankClient;
import com.aiagent.rag.service.config.executor.RagSearchExecutor;
import com.aiagent.rag.service.model.KnowledgeChunk;
import com.aiagent.rag.service.model.RerankScore;
import com.aiagent.rag.service.model.RetrievedChunk;
import com.aiagent.rag.service.repository.KnowledgeSearchStore;
import com.aiagent.rag.service.service.RagSearchService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 验证测试检索服务的请求校验和结果数量边界。
 */
class RagSearchServiceTests {

    private RagSearchExecutor searchExecutor;
    private RagSearchService ragSearchService;

    @BeforeEach
    void setUp() {
        RagRetrievalProperties properties = new RagRetrievalProperties();
        searchExecutor = new RagSearchExecutor(properties);
        ragSearchService = createService(searchExecutor);
    }

    @AfterEach
    void tearDown() {
        searchExecutor.close();
    }

    @Test
    void shouldReturnStableKnowledgeResults() {
        RagSearchRequest request = request("连接池耗尽怎么排查", 1);

        RagSearchResponse response = ragSearchService.search(request);

        assertThat(response.getKnowledgeBaseId()).isEqualTo("troubleshooting");
        assertThat(response.getItems()).hasSize(1);
        assertThat(response.getItems().get(0).getSource())
            .isEqualTo("runbook/order-service/connection-pool.md");
    }

    @Test
    void shouldRejectInvalidTopK() {
        RagSearchRequest request = request("查询", 51);

        assertThatThrownBy(() -> ragSearchService.search(request))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("topK 必须在 1 到 50 之间");
    }

    @Test
    void shouldFuseRetrievalAndRerankRanksForRouteSearch() {
        RetrievedChunk first = routeChunk("service-a");
        RetrievedChunk middle = routeChunk("service-middle");
        RetrievedChunk rerankFirst = routeChunk("service-b");
        KnowledgeSearchStore store = new KnowledgeSearchStore() {
            @Override
            public void upsert(List<KnowledgeChunk> chunks) {
            }

            @Override
            public List<RetrievedChunk> keywordSearch(String query, String knowledgeBaseId,
                Map<String, String> filters, int limit) {
                return List.of(first, middle, rerankFirst);
            }

            @Override
            public List<RetrievedChunk> denseSearch(List<Float> queryVector, String knowledgeBaseId,
                Map<String, String> filters, int limit) {
                return List.of();
            }
        };
        RerankClient rerankClient = (query, documents, topK) -> List.of(
            new RerankScore(2, 0.99D), new RerankScore(0, 0.90D), new RerankScore(1, 0.80D));
        RagRetrievalProperties properties = new RagRetrievalProperties();
        properties.setCandidateSize(3);
        properties.setRerankTopK(3);
        RagSearchService service = new RagSearchService(texts -> List.of(vector()), rerankClient, store,
            properties, searchExecutor);
        RagSearchRequest request = request("播放异常", 2);
        request.setRouteAwareRanking(true);

        RagSearchResponse response = service.search(request);

        assertThat(response.getItems()).extracting(RagSearchItem::getDocumentId)
            .containsExactly("service-a", "service-b");
    }

    /**
     * 构造步骤：1、设置查询文本；2、指定测试知识库；3、设置返回数量。
     */
    private RagSearchRequest request(String query, int topK) {
        RagSearchRequest request = new RagSearchRequest();
        request.setQuery(query);
        request.setKnowledgeBaseId("troubleshooting");
        request.setTopK(topK);
        return request;
    }

    /** 构造步骤：1、模拟向量服务；2、模拟 ES 两路召回；3、用真实 RRF 验证排序规则。 */
    private RagSearchService createService(RagSearchExecutor searchExecutor) {
        EmbeddingClient embeddingClient = texts -> List.of(vector());
        RerankClient rerankClient = (query, documents, topK) -> List.of(new RerankScore(0, 0.99D));
        RetrievedChunk chunk = new RetrievedChunk("chunk-connection-pool-001", "订单服务连接池排障手册",
            "检查连接池活跃连接数。",
            "文档：订单服务\n章节：连接池\n正文：检查连接池活跃连接数。",
            "runbook/order-service/connection-pool.md", List.of("连接池"), Map.of(), 0.93D);
        KnowledgeSearchStore store = new KnowledgeSearchStore() {
            @Override
            public void upsert(List<com.aiagent.rag.service.model.KnowledgeChunk> chunks) {
            }

            @Override
            public List<RetrievedChunk> keywordSearch(String query, String knowledgeBaseId,
                Map<String, String> filters, int limit) {
                return List.of(chunk);
            }

            @Override
            public List<RetrievedChunk> denseSearch(List<Float> queryVector, String knowledgeBaseId,
                Map<String, String> filters, int limit) {
                return List.of(chunk);
            }
        };
        RagRetrievalProperties properties = new RagRetrievalProperties();
        properties.setTopK(3);
        properties.setCandidateSize(3);
        properties.setRerankTopK(3);
        return new RagSearchService(embeddingClient, rerankClient, store, properties, searchExecutor);
    }

    /**
     * 构造入口路由排名测试数据，验证服务级融合不会被单个 Chunk 的精排顺序完全覆盖。
     */
    private RetrievedChunk routeChunk(String documentId) {
        return new RetrievedChunk("chunk-" + documentId, documentId, 1, documentId, "内容",
            "检索内容", "source-" + documentId, List.of("入口卡"), Map.of(), 0.9D);
    }

    private List<Float> vector() {
        return IntStream.range(0, 1024).mapToObj(index -> 0.01F).toList();
    }
}
