package com.aiagent.rag.service.repository;

import com.aiagent.rag.service.config.properties.AppProperties.ElasticsearchProperties;
import com.aiagent.rag.service.config.properties.AppProperties.RagRetrievalProperties;
import com.aiagent.rag.service.config.http.RagRestClientFactory;
import com.aiagent.rag.service.model.KnowledgeChunk;
import com.aiagent.rag.service.model.RetrievedChunk;
import com.aiagent.rag.service.repository.index.KnowledgeChunkIndex;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 基于 Elasticsearch 的 Dense + BM25 存储实现。
 *
 * <p>Index Template 路径：classpath:elasticsearch/rag-knowledge-chunk-template.json。</p>
 * <p>模板匹配 rag-knowledge-chunk-* 索引，字段分工如下：</p>
 * <ul>
 *     <li>content：原始 Chunk，只返回给模型和用户，不参与倒排索引。</li>
 *     <li>retrievalContent：带文档和章节上下文的检索文本，用于 BM25、Embedding 和 Reranker。</li>
 *     <li>embedding：retrievalContent 生成的 1024 维向量，用于 Dense KNN。</li>
 *     <li>headingPath、location、searchTerms：分别保存结构、原文位置和精确检索词。</li>
 * </ul>
 */
@Component
public class ElasticsearchKnowledgeSearchStore implements KnowledgeSearchStore {

    private static final int VECTOR_DIMENSION = 1024;
    private static final int MAX_BULK_FAILURE_DETAILS = 3;
    private static final String TEMPLATE_NAME = "rag-knowledge-chunk-template";
    private static final Pattern SEARCH_TERM_PATTERN = Pattern.compile(
        "(?<![\\p{L}\\p{N}])(?:[A-Za-z][A-Za-z0-9_./:-]{1,}|\\d{2,})(?![\\p{L}\\p{N}])");
    private static final List<String> SOURCE_FIELDS = List.of(
        "chunkId", "documentId", "documentVersion", "title", "content", "retrievalContent", "sourceUri",
        "headingPath", "location");

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final ElasticsearchProperties properties;
    private final RagRetrievalProperties retrievalProperties;
    private final Map<String, Object> indexTemplate;
    private final AtomicBoolean initialized = new AtomicBoolean();

    public ElasticsearchKnowledgeSearchStore(ElasticsearchProperties properties,
        RagRetrievalProperties retrievalProperties,
        ObjectMapper objectMapper) {
        this.properties = properties;
        this.retrievalProperties = retrievalProperties;
        this.objectMapper = objectMapper;
        this.indexTemplate = loadIndexTemplate();
        this.restClient = RagRestClientFactory.create(properties.getBaseUrl(), properties.getRequestTimeout());
    }

    @Override
    public void upsert(List<KnowledgeChunk> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return;
        }
        ensureIndex();
        bulkUpsert(chunks);
    }

    @Override
    public List<RetrievedChunk> keywordSearch(String query, String knowledgeBaseId,
        Map<String, String> filters, int limit) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", limit);
        body.put("_source", SOURCE_FIELDS);
        Map<String, Object> bool = new LinkedHashMap<>();
        bool.put("filter", buildFilters(knowledgeBaseId, filters));
        List<Map<String, Object>> should = new ArrayList<>();
        should.add(Map.of("match", Map.of("title", Map.of("query", query, "boost", 3))));
        should.add(Map.of("match", Map.of("retrievalContent", Map.of("query", query, "boost", 1))));
        List<String> searchTerms = extractSearchTerms(query);
        if (!searchTerms.isEmpty()) {
            should.add(Map.of("terms", Map.of("searchTerms", searchTerms, "boost", 5)));
        }
        bool.put("should", should);
        bool.put("minimum_should_match", 1);
        body.put("query", Map.of("bool", bool));
        ensureIndex();
        return search(body);
    }

    @Override
    public List<RetrievedChunk> denseSearch(List<Float> queryVector, String knowledgeBaseId,
        Map<String, String> filters, int limit) {
        if (queryVector == null || queryVector.size() != VECTOR_DIMENSION) {
            throw new IllegalArgumentException("Query embedding 必须是 1024 维");
        }
        Map<String, Object> knn = new LinkedHashMap<>();
        knn.put("field", "embedding");
        knn.put("query_vector", queryVector);
        knn.put("k", limit);
        knn.put("num_candidates", Math.max(retrievalProperties.getNumCandidates(), limit));
        List<Map<String, Object>> queryFilters = buildFilters(knowledgeBaseId, filters);
        if (!queryFilters.isEmpty()) {
            knn.put("filter", Map.of("bool", Map.of("filter", queryFilters)));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", limit);
        body.put("_source", SOURCE_FIELDS);
        body.put("knn", knn);
        ensureIndex();
        return search(body);
    }

    @Override
    public void deleteObsoleteDocumentChunks(String knowledgeBaseId, String documentId,
        int currentVersion) {
        Map<String, Object> query = documentFilter(knowledgeBaseId, documentId);
        query.put("must_not", List.of(Map.of("term", Map.of("documentVersion", currentVersion))));
        deleteByQuery(Map.of("query", Map.of("bool", query)));
    }

    @Override
    public void deleteDocumentChunks(String knowledgeBaseId, String documentId) {
        deleteByQuery(Map.of("query", Map.of("bool", documentFilter(knowledgeBaseId, documentId))));
    }

    @Override
    public List<RetrievedChunk> listDocumentChunks(String knowledgeBaseId, String documentId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", 1000);
        body.put("_source", SOURCE_FIELDS);
        body.put("sort", List.of(Map.of("chunkIndex", "asc")));
        body.put("query", Map.of("bool", documentFilter(knowledgeBaseId, documentId)));
        ensureIndex();
        return search(body);
    }

    private void deleteByQuery(Map<String, Object> body) {
        ensureIndex();
        restClient.post()
            // Delete By Query 的 refresh 仅支持布尔值，true 保证删除完成后搜索立即可见。
            .uri(indexPath() + "/_delete_by_query?refresh=true&conflicts=proceed")
            .contentType(MediaType.APPLICATION_JSON)
            .body(body)
            .retrieve()
            .onStatus(status -> status.isError(), (request, response) ->
                throwEsError(response, "ES 删除文档 Chunk 失败"))
            .toBodilessEntity();
    }

    private Map<String, Object> documentFilter(String knowledgeBaseId, String documentId) {
        return new LinkedHashMap<>(Map.of("filter", List.of(
            Map.of("term", Map.of("knowledgeBaseId", knowledgeBaseId)),
            Map.of("term", Map.of("documentId", documentId)))));
    }

    private synchronized void ensureIndex() {
        if (initialized.get()) {
            return;
        }
        ensureTemplate();
        int indexStatus = restClient.head()
            .uri(indexPath())
            .exchange((request, response) -> response.getStatusCode().value());
        if (indexStatus >= 200 && indexStatus < 300) {
            initialized.set(true);
        } else if (indexStatus == 404) {
            createIndex();
        } else {
            throw new IllegalStateException("ES Chunk 索引检查失败，HTTP 状态码=" + indexStatus);
        }
    }

    private void ensureTemplate() {
        restClient.put()
            .uri("/_index_template/" + TEMPLATE_NAME)
            .contentType(MediaType.APPLICATION_JSON)
            .body(indexTemplate)
            .retrieve()
            .onStatus(status -> status.isError(), (request, response) ->
                throwEsError(response, "创建 ES Index Template 失败"))
            .toBodilessEntity();
    }

    private void createIndex() {
        restClient.put()
            .uri(indexPath())
            .exchange((request, response) -> {
                String message = readResponseBody(response, "无响应体");
                if (response.getStatusCode().is2xxSuccessful()
                    || isAlreadyExistsResponse(response.getStatusCode().value(), message)) {
                    // 并发请求可能同时发现索引不存在，索引已创建时可以安全复用。
                    initialized.set(true);
                    return null;
                }
                throw new IllegalStateException("创建 ES 索引失败: " + message);
            });
    }

    private boolean isAlreadyExistsResponse(int status, String message) {
        return status == 400 && message.contains("resource_already_exists_exception");
    }

    private void bulkUpsert(List<KnowledgeChunk> chunks) {
        StringBuilder payload = new StringBuilder();
        for (KnowledgeChunk chunk : chunks) {
            try {
                payload.append(objectMapper.writeValueAsString(Map.of(
                    "index", Map.of("_index", properties.getIndexName(), "_id", chunk.getChunkId()))));
                payload.append('\n');
                payload.append(objectMapper.writeValueAsString(KnowledgeChunkIndex.from(chunk)));
                payload.append('\n');
            } catch (Exception exception) {
                throw new IllegalStateException("构造 ES Bulk 请求失败", exception);
            }
        }
        // 显式转为 UTF-8 字节，避免字符串转换器按默认字符集损坏中文检索内容。
        byte[] payloadBytes = payload.toString().getBytes(StandardCharsets.UTF_8);
        JsonNode response = restClient.post()
            .uri(indexPath() + "/_bulk")
            .contentType(MediaType.APPLICATION_NDJSON)
            .body(payloadBytes)
            .retrieve()
            .onStatus(status -> status.isError(), (request, responseBody) ->
                throwEsError(responseBody, "ES Bulk 请求失败"))
            .body(JsonNode.class);
        validateBulkResponse(response);
    }

    private List<RetrievedChunk> search(Map<String, Object> body) {
        JsonNode response = restClient.post()
            .uri(indexPath() + "/_search")
            .contentType(MediaType.APPLICATION_JSON)
            .body(body)
            .retrieve()
            .onStatus(status -> status.isError(), (request, responseBody) ->
                throwEsError(responseBody, "ES 搜索失败"))
            .body(JsonNode.class);
        return parseHits(response);
    }

    private void validateBulkResponse(JsonNode root) {
        if (!root.path("errors").asBoolean(false)) {
            return;
        }
        List<String> failures = new ArrayList<>();
        // Bulk 整体可能返回 200，必须逐项提取错误，否则无法定位具体的字段映射问题。
        for (JsonNode item : root.path("items")) {
            for (Map.Entry<String, JsonNode> entry : item.properties()) {
                JsonNode result = entry.getValue();
                JsonNode error = result.path("error");
                if (error.isMissingNode() || error.isNull()) {
                    continue;
                }
                String reason = error.path("reason").asText(error.toString());
                failures.add("操作=" + entry.getKey() + "，编号=" + result.path("_id").asText()
                    + "，状态码=" + result.path("status").asInt() + "，原因=" + reason);
                if (failures.size() >= MAX_BULK_FAILURE_DETAILS) {
                    break;
                }
            }
            if (failures.size() >= MAX_BULK_FAILURE_DETAILS) {
                break;
            }
        }
        String detail = failures.isEmpty() ? root.toString() : String.join("; ", failures);
        throw new IllegalStateException("ES Bulk 响应包含失败项: " + detail);
    }

    private void throwEsError(ClientHttpResponse response, String operation) {
        throw new IllegalStateException(operation + ": " + readResponseBody(response, "无响应体"));
    }

    private String readResponseBody(ClientHttpResponse response, String defaultMessage) {
        try {
            byte[] content = response.getBody().readAllBytes();
            return content.length == 0 ? defaultMessage
                : new String(content, java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException exception) {
            return defaultMessage + "（错误响应读取失败）";
        }
    }

    private List<RetrievedChunk> parseHits(JsonNode root) {
        List<RetrievedChunk> result = new ArrayList<>();
        for (JsonNode hit : root.path("hits").path("hits")) {
            JsonNode source = hit.path("_source");
            result.add(new RetrievedChunk(
                source.path("chunkId").asText(hit.path("_id").asText()),
                source.path("documentId").asText(),
                source.path("documentVersion").asInt(),
                source.path("title").asText(),
                source.path("content").asText(),
                source.path("retrievalContent").asText(),
                source.path("sourceUri").asText(),
                readStringList(source.path("headingPath")),
                readObject(source.path("location")),
                hit.path("_score").asDouble()));
        }
        return List.copyOf(result);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> loadIndexTemplate() {
        ClassPathResource resource = new ClassPathResource("es/rag-knowledge-chunk-template.json");
        try (var inputStream = resource.getInputStream()) {
            return objectMapper.readValue(inputStream, Map.class);
        } catch (Exception exception) {
            throw new IllegalStateException("读取 ES Index Template 失败", exception);
        }
    }

    private List<Map<String, Object>> buildFilters(String knowledgeBaseId, Map<String, String> filters) {
        List<Map<String, Object>> result = new ArrayList<>();
        result.add(Map.of("term", Map.of("knowledgeBaseId", knowledgeBaseId)));
        if (filters == null) {
            return result;
        }
        for (Map.Entry<String, String> entry : filters.entrySet()) {
            if (!List.of("tenantId", "documentId", "sourceType", "headingPath").contains(entry.getKey())) {
                throw new IllegalArgumentException("不支持的检索过滤字段: " + entry.getKey());
            }
            result.add(Map.of("term", Map.of(entry.getKey(), entry.getValue())));
        }
        return result;
    }

    private List<String> readStringList(JsonNode node) {
        List<String> values = new ArrayList<>();
        if (node.isArray()) {
            for (JsonNode value : node) {
                values.add(value.asText());
            }
        }
        return List.copyOf(values);
    }

    private List<String> extractSearchTerms(String query) {
        List<String> terms = new ArrayList<>();
        Matcher matcher = SEARCH_TERM_PATTERN.matcher(query);
        while (matcher.find()) {
            terms.add(matcher.group());
        }
        return terms.stream().distinct().toList();
    }

    private Map<String, Object> readObject(JsonNode node) {
        Map<String, Object> values = new LinkedHashMap<>();
        if (node.isObject()) {
            node.properties().forEach(entry -> values.put(entry.getKey(), entry.getValue().asText()));
        }
        return Map.copyOf(values);
    }

    private String indexPath() {
        return "/" + properties.getIndexName();
    }
}
