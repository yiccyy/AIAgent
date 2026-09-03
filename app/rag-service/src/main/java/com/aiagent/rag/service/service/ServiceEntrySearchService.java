package com.aiagent.rag.service.service;

import com.aiagent.rag.service.api.request.RagSearchRequest;
import com.aiagent.rag.service.api.request.ServiceEntrySearchRequest;
import com.aiagent.rag.service.api.response.RagSearchItem;
import com.aiagent.rag.service.api.response.RagSearchResponse;
import com.aiagent.rag.service.api.response.ServiceEntryCandidate;
import com.aiagent.rag.service.api.response.ServiceEntrySearchResponse;
import com.aiagent.rag.service.config.properties.AppProperties.ServiceEntryProperties;
import com.aiagent.rag.service.model.KnowledgeDocument;
import com.aiagent.rag.service.repository.KnowledgeDocumentStore;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 服务入口检索服务，把通用 Chunk 检索结果转换为可直接调用实时工具的 appId 候选。
 */
@Service
public class ServiceEntrySearchService {

    private static final Logger LOGGER = LoggerFactory.getLogger(ServiceEntrySearchService.class);
    private static final String ENTRY_CARD_HEADING = "入口卡";
    private static final String READY_STATUS = "READY";
    private static final Pattern ENTRY_CARD_PATTERN = Pattern.compile(
        "(?ms)^##\\s+入口卡\\s*$\\R(.*?)(?=^##\\s+|\\z)");

    private final RagSearchService ragSearchService;
    private final KnowledgeDocumentStore documentStore;
    private final ServiceEntryProperties properties;

    public ServiceEntrySearchService(RagSearchService ragSearchService, KnowledgeDocumentStore documentStore,
        ServiceEntryProperties properties) {
        this.ragSearchService = ragSearchService;
        this.documentStore = documentStore;
        this.properties = properties;
    }

    /**
     * 功能：从服务说明知识库中召回最适合作为排查起点的服务。
     * 执行步骤：1、校验并组合问题线索；2、只检索入口卡 Chunk；
     * 3、按文档去重并批量读取完整原文；4、校验文档版本和身份；
     * 5、从完整入口卡组装限定数量的候选服务。
     */
    public ServiceEntrySearchResponse search(ServiceEntrySearchRequest request) {
        validateRequest(request);
        String query = buildQuery(request);
        RagSearchRequest ragRequest = new RagSearchRequest();
        ragRequest.setQuery(query);
        ragRequest.setKnowledgeBaseId(properties.getKnowledgeBaseId());
        ragRequest.setTopK(properties.getCandidateCount() * 3);
        ragRequest.setFilters(Map.of("headingPath", ENTRY_CARD_HEADING));
        // 入口定位以 Top1 准确率为主，直接采用 Reranker 排名，避免原始召回排名二次干扰精排结果。
        // ragRequest.setRouteAwareRanking(true);
        // ragRequest.setRouteRetrievalRankWeight(properties.getRetrievalRankWeight());
        RagSearchResponse ragResponse = ragSearchService.search(ragRequest);
        List<ServiceEntryCandidate> candidates = convertCandidates(ragResponse.getItems());
        return new ServiceEntrySearchResponse(query, properties.getKnowledgeBaseId(), candidates);
    }

    /** 按 RAG 排序对文档去重，再用完整原文组装候选，避免入口卡分块导致字段缺失。 */
    private List<ServiceEntryCandidate> convertCandidates(List<RagSearchItem> items) {
        Map<String, RagSearchItem> bestHits = selectBestDocumentHits(items);
        Map<String, KnowledgeDocument> documents = loadDocuments(bestHits);
        Map<String, ServiceEntryCandidate> candidates = new LinkedHashMap<>();
        for (RagSearchItem item : bestHits.values()) {
            KnowledgeDocument document = documents.get(item.getDocumentId());
            ServiceEntryCandidate candidate = convertCandidate(item, document, candidates.size() + 1);
            if (candidate != null) {
                candidates.putIfAbsent(candidate.getAppId(), candidate);
            }
            if (candidates.size() >= properties.getCandidateCount()) {
                break;
            }
        }
        return List.copyOf(candidates.values());
    }

    /** 保留每份文档排名最高的 Chunk，使文档内多个命中不重复占用候选数量。 */
    private Map<String, RagSearchItem> selectBestDocumentHits(List<RagSearchItem> items) {
        Map<String, RagSearchItem> bestHits = new LinkedHashMap<>();
        for (RagSearchItem item : items) {
            if (item != null && !blank(item.getDocumentId())) {
                bestHits.putIfAbsent(item.getDocumentId(), item);
            }
        }
        return bestHits;
    }

    /** 一次读取全部候选原文，并按 documentId 建立稳定映射。 */
    private Map<String, KnowledgeDocument> loadDocuments(Map<String, RagSearchItem> bestHits) {
        List<KnowledgeDocument> documents = documentStore.getByIds(properties.getKnowledgeBaseId(),
            List.copyOf(bestHits.keySet()));
        return documents.stream().collect(Collectors.toMap(KnowledgeDocument::getDocumentId,
            Function.identity(), (first, ignored) -> first, LinkedHashMap::new));
    }

    /** 校验 Chunk 与完整文档属于同一可用版本，再从完整入口卡组装候选。 */
    private ServiceEntryCandidate convertCandidate(RagSearchItem item, KnowledgeDocument document, int rank) {
        if (!isSameReadyDocument(item, document)) {
            return null;
        }
        String entryCard = extractEntryCard(document.getContent());
        String appId = readField(entryCard, "app_id");
        if (blank(appId) || !appId.equals(item.getDocumentId())) {
            LOGGER.warn("跳过身份不一致的入口服务文档，documentId={}，appId={}，chunkId={}",
                item.getDocumentId(), appId, item.getChunkId());
            return null;
        }
        return new ServiceEntryCandidate(rank, appId, readField(entryCard, "服务名"),
            readField(entryCard, "入口属性"), readField(entryCard, "负责范围"),
            readField(entryCard, "业务范围"), readField(entryCard, "常见关键词"),
            readField(entryCard, "常见标识"), readField(entryCard, "首查判断"),
            readField(entryCard, "分流原则"), item.getDocumentId(), document.getDocumentVersion(),
            item.getChunkId(), item.getSource(), item.getScore());
    }

    /** 文档缺失、未就绪或版本不一致时跳过，避免把旧 Chunk 与新原文拼成错误候选。 */
    private boolean isSameReadyDocument(RagSearchItem item, KnowledgeDocument document) {
        if (document == null) {
            LOGGER.warn("跳过缺少完整原文的入口服务文档，documentId={}，chunkId={}",
                item.getDocumentId(), item.getChunkId());
            return false;
        }
        boolean sameDocument = item.getDocumentId().equals(document.getDocumentId());
        boolean sameKnowledgeBase = properties.getKnowledgeBaseId().equals(document.getKnowledgeBaseId());
        boolean sameVersion = item.getDocumentVersion() == document.getDocumentVersion();
        if (sameDocument && sameKnowledgeBase && sameVersion && READY_STATUS.equals(document.getStatus())) {
            return true;
        }
        LOGGER.warn("跳过状态或版本不一致的入口服务文档，documentId={}，chunkVersion={}，"
                + "documentVersion={}，status={}", item.getDocumentId(), item.getDocumentVersion(),
            document.getDocumentVersion(), document.getStatus());
        return false;
    }

    /** 从完整 Markdown 中提取入口卡章节，详情卡内容不会参与结构化字段解析。 */
    private String extractEntryCard(String content) {
        if (content == null) {
            return "";
        }
        Matcher matcher = ENTRY_CARD_PATTERN.matcher(content);
        return matcher.find() ? matcher.group(1).strip() : "";
    }

    /** 从固定入口卡字段中读取值；去除 Markdown 行内代码标记，保留业务文本原义。 */
    private String readField(String content, String fieldName) {
        if (content == null) {
            return "";
        }
        String prefix = "- " + fieldName + "：";
        for (String line : content.split("\\R")) {
            if (line.startsWith(prefix)) {
                return line.substring(prefix.length()).replace("`", "").strip();
            }
        }
        return "";
    }

    /** 组合用户现象和补充线索，避免模型自行决定知识库或拼接内部检索指令。 */
    private String buildQuery(ServiceEntrySearchRequest request) {
        StringBuilder query = new StringBuilder(request.getProblemDescription().strip());
        if (!request.getClues().isEmpty()) {
            query.append("\n补充线索：");
            query.append(String.join("；", request.getClues()));
        }
        return query.toString();
    }

    /** 校验公网问题输入边界，防止超长描述和大量线索占用检索资源。 */
    private void validateRequest(ServiceEntrySearchRequest request) {
        if (request == null || blank(request.getProblemDescription())) {
            throw new IllegalArgumentException("problemDescription 不能为空");
        }
        if (request.getProblemDescription().length() > 2000) {
            throw new IllegalArgumentException("problemDescription 不能超过 2000 个字符");
        }
        List<String> clues = request.getClues() == null ? new ArrayList<>() : request.getClues();
        if (clues.size() > 10 || clues.stream().anyMatch(clue -> clue == null || clue.length() > 200)) {
            throw new IllegalArgumentException("clues 最多十项，且每项不能超过 200 个字符");
        }
    }

    private boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
