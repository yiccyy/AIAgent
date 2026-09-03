package com.aiagent.rag.service;

import com.aiagent.rag.service.api.request.RagSearchRequest;
import com.aiagent.rag.service.api.request.ServiceEntrySearchRequest;
import com.aiagent.rag.service.api.response.RagSearchItem;
import com.aiagent.rag.service.api.response.RagSearchResponse;
import com.aiagent.rag.service.api.response.ServiceEntrySearchResponse;
import com.aiagent.rag.service.config.properties.AppProperties.ServiceEntryProperties;
import com.aiagent.rag.service.model.KnowledgeDocument;
import com.aiagent.rag.service.repository.KnowledgeDocumentStore;
import com.aiagent.rag.service.service.RagSearchService;
import com.aiagent.rag.service.service.ServiceEntrySearchService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 验证入口服务检索由 Chunk 确定排序，并从完整文档稳定组装候选字段。
 */
class ServiceEntrySearchServiceTests {

    @Test
    void shouldBuildCandidateFromFullDocumentWhenMatchedChunkHasNoAppId() {
        // 1、模拟只含关键词的后续 Chunk；2、返回完整文档；3、验证候选字段和检索范围。
        TestContext context = context();
        RagSearchItem playerHit = hit("main.bangumi.player-gateway", 2, "- 常见关键词：播放失败", 0.93D);
        RagSearchItem authHit = hit("playauth-service", 1, "- 常见关键词：鉴权失败", 0.81D);
        when(context.ragSearchService().search(any())).thenReturn(searchResponse(playerHit, authHit));
        when(context.documentStore().getByIds(eq("service-description"), anyList())).thenReturn(List.of(
            document("main.bangumi.player-gateway", 2,
                entryCard("main.bangumi.player-gateway", "播放器网关服务")),
            document("playauth-service", 1, entryCard("playauth-service", "播放鉴权服务"))));

        ServiceEntrySearchResponse response = context.service().search(request());

        assertThat(response.getRecommendedService().getAppId()).isEqualTo("main.bangumi.player-gateway");
        assertThat(response.getRecommendedService().getServiceName()).isEqualTo("播放器网关服务");
        assertThat(response.getRecommendedService().getEntryType()).isEqualTo("否");
        assertThat(response.getRecommendedService().getKeywords()).isEqualTo("播放失败、无法播放");
        assertThat(response.getFallbackServices()).extracting(candidate -> candidate.getAppId())
            .containsExactly("playauth-service");
    }

    @Test
    void shouldKeepHighestRankedChunkForEachDocument() {
        // 1、同一文档返回两个 Chunk；2、验证入口服务层保留最高排名 Chunk 的审计信息。
        TestContext context = context();
        RagSearchItem bestHit = hit("main.bangumi.player-gateway", 2, "关键词 Chunk", 0.95D);
        RagSearchItem repeatedHit = new RagSearchItem("播放器网关", "main.bangumi.player-gateway", 2,
            "其他 Chunk", "source-lower", "chunk-lower", 0.80D, List.of("入口卡"), Map.of());
        when(context.ragSearchService().search(any())).thenReturn(searchResponse(bestHit, repeatedHit));
        when(context.documentStore().getByIds(eq("service-description"), anyList())).thenReturn(List.of(
            document("main.bangumi.player-gateway", 2,
                entryCard("main.bangumi.player-gateway", "播放器网关服务"))));

        ServiceEntrySearchResponse response = context.service().search(request());

        assertThat(response.getRecommendedService().getChunkId()).isEqualTo("chunk-main.bangumi.player-gateway");
        assertThat(response.getRecommendedService().getScore()).isEqualTo(0.95D);
        assertThat(response.getFallbackServices()).isEmpty();
        verify(context.documentStore()).getByIds("service-description", List.of("main.bangumi.player-gateway"));
        verifySearchRequest(context.ragSearchService());
    }

    @Test
    void shouldSkipCandidateWhenFullDocumentAppIdDoesNotMatchDocumentId() {
        // 1、构造身份不一致的完整入口卡；2、执行检索；
        // 3、验证错误 appId 不进入实时工具链路。
        TestContext context = context();
        RagSearchItem hit = hit("wrong-service", 1, "匹配内容", 0.99D);
        when(context.ragSearchService().search(any())).thenReturn(searchResponse(hit));
        when(context.documentStore().getByIds(eq("service-description"), anyList())).thenReturn(List.of(
            document("wrong-service", 1, entryCard("main.bangumi.player-gateway", "播放器网关服务"))));

        ServiceEntrySearchResponse response = context.service().search(request());

        assertThat(response.getRecommendedService()).isNull();
        assertThat(response.getFallbackServices()).isEmpty();
    }

    @Test
    void shouldSkipCandidateWhenChunkAndDocumentVersionsDiffer() {
        // 1、构造新旧版本不一致的数据；2、执行检索；3、验证不会拼接不同版本。
        TestContext context = context();
        RagSearchItem oldHit = hit("main.bangumi.player-gateway", 1, "旧版本 Chunk", 0.99D);
        when(context.ragSearchService().search(any())).thenReturn(searchResponse(oldHit));
        when(context.documentStore().getByIds(eq("service-description"), anyList())).thenReturn(List.of(
            document("main.bangumi.player-gateway", 2,
                entryCard("main.bangumi.player-gateway", "播放器网关服务"))));

        ServiceEntrySearchResponse response = context.service().search(request());

        assertThat(response.getRecommendedService()).isNull();
    }

    private TestContext context() {
        RagSearchService ragSearchService = mock(RagSearchService.class);
        KnowledgeDocumentStore documentStore = mock(KnowledgeDocumentStore.class);
        ServiceEntryProperties properties = new ServiceEntryProperties();
        properties.setKnowledgeBaseId("service-description");
        properties.setCandidateCount(3);
        return new TestContext(ragSearchService, documentStore,
            new ServiceEntrySearchService(ragSearchService, documentStore, properties));
    }

    private ServiceEntrySearchRequest request() {
        ServiceEntrySearchRequest request = new ServiceEntrySearchRequest();
        request.setProblemDescription("视频无法播放");
        request.setClues(List.of("epid=100"));
        return request;
    }

    private RagSearchResponse searchResponse(RagSearchItem... items) {
        return new RagSearchResponse("播放失败", "service-description", List.of(items));
    }

    private RagSearchItem hit(String documentId, int version, String content, double score) {
        return new RagSearchItem("入口服务", documentId, version, content, "source-" + documentId,
            "chunk-" + documentId, score, List.of("入口卡"), Map.of());
    }

    private KnowledgeDocument document(String documentId, int version, String entryCard) {
        String content = "# " + documentId + "\n\n## 入口卡\n\n" + entryCard
            + "\n\n## 详情卡\n\n详情内容";
        return new KnowledgeDocument(documentId, "service-description", documentId, content,
            "source-" + documentId, version, "READY", 3, "strategy", "embedding-model",
            "content-hash", "created-at", "updated-at");
    }

    private String entryCard(String appId, String serviceName) {
        return """
            - app_id：`%s`
            - 服务名：%s
            - 入口属性：否
            - 负责范围：播放请求入口、内容定位
            - 业务范围：播放、下载、清晰度
            - 常见关键词：播放失败、无法播放
            - 常见标识：`epid`、`cid`
            - 首查判断：播放失败时先查本服务
            - 分流原则：按下游证据继续分流
            """.formatted(appId, serviceName).strip();
    }

    private void verifySearchRequest(RagSearchService ragSearchService) {
        ArgumentCaptor<RagSearchRequest> captor = ArgumentCaptor.forClass(RagSearchRequest.class);
        verify(ragSearchService).search(captor.capture());
        assertThat(captor.getValue().getKnowledgeBaseId()).isEqualTo("service-description");
        assertThat(captor.getValue().getFilters()).containsEntry("headingPath", "入口卡");
        assertThat(captor.getValue().isRouteAwareRanking()).isFalse();
        assertThat(captor.getValue().getRouteRetrievalRankWeight()).isEqualTo(0.5D);
        assertThat(captor.getValue().getQuery()).contains("视频无法播放", "epid=100");
    }

    /** 测试依赖集合，避免每个用例重复构造 Mock 和服务。 */
    private static class TestContext {

        private final RagSearchService ragSearchService;
        private final KnowledgeDocumentStore documentStore;
        private final ServiceEntrySearchService service;

        private TestContext(RagSearchService ragSearchService, KnowledgeDocumentStore documentStore,
            ServiceEntrySearchService service) {
            this.ragSearchService = ragSearchService;
            this.documentStore = documentStore;
            this.service = service;
        }

        private RagSearchService ragSearchService() {
            return ragSearchService;
        }

        private KnowledgeDocumentStore documentStore() {
            return documentStore;
        }

        private ServiceEntrySearchService service() {
            return service;
        }
    }
}
