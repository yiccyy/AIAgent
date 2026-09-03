package com.aiagent.rag.service.repository;

import com.aiagent.rag.service.config.properties.AppProperties.ElasticsearchProperties;
import com.aiagent.rag.service.config.http.RagRestClientFactory;
import com.aiagent.rag.service.model.KnowledgeBaseSummary;
import com.aiagent.rag.service.model.KnowledgeDocument;
import com.aiagent.rag.service.repository.index.KnowledgeDocumentIndex;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 使用 ES 保存文档元数据和原文，保证管理端重启后仍可继续编辑和预览。
 *
 * <p>Index Template 路径：classpath:elasticsearch/rag-knowledge-document-template.json。</p>
 * <p>模板匹配 rag-knowledge-document-* 索引，保存正文、版本、处理状态、Chunk 数量和哈希；
 * 该索引不承载 Chunk 级 Dense KNN 检索。</p>
 */
@Component
public class ElasticsearchKnowledgeDocumentStore implements KnowledgeDocumentStore {

    private static final String TEMPLATE_NAME = "rag-knowledge-document-template";

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final ElasticsearchProperties properties;
    private final Map<String, Object> indexTemplate;
    private final AtomicBoolean initialized = new AtomicBoolean();

    public ElasticsearchKnowledgeDocumentStore(ElasticsearchProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.indexTemplate = loadIndexTemplate();
        this.restClient = RagRestClientFactory.create(properties.getBaseUrl(), properties.getRequestTimeout());
    }

    @Override
    public void upsert(KnowledgeDocument document) {
        ensureIndex();
        restClient.put()
            .uri(indexPath() + "/_doc/" + document.getDocumentId())
            .contentType(MediaType.APPLICATION_JSON)
            .body(KnowledgeDocumentIndex.from(document))
            .retrieve()
            .onStatus(status -> status.isError(), (request, response) ->
                throwEsError(response, "ES 文档写入失败"))
            .toBodilessEntity();
    }

    @Override
    public List<KnowledgeDocument> list(String knowledgeBaseId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", 1000);
        body.put("_source", List.of("documentId", "knowledgeBaseId", "title", "sourceUri",
            "documentVersion", "status", "chunkCount", "chunkStrategyVersion", "embeddingModel",
            "contentHash", "createdAt", "updatedAt"));
        body.put("sort", List.of(Map.of("updatedAt", "desc")));
        body.put("query", Map.of("term", Map.of("knowledgeBaseId", knowledgeBaseId)));
        ensureIndex();
        return search(body);
    }

    @Override
    public List<KnowledgeBaseSummary> listKnowledgeBases() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", 0);
        body.put("aggs", Map.of("knowledgeBases", Map.of("terms",
            Map.of("field", "knowledgeBaseId", "size", 1000))));
        ensureIndex();
        return searchKnowledgeBases(body);
    }

    @Override
    public KnowledgeDocument get(String knowledgeBaseId, String documentId) {
        ensureIndex();
        JsonNode response = restClient.get()
            .uri(indexPath() + "/_doc/" + documentId)
            .retrieve()
            .onStatus(status -> status.value() == 404,
                (request, httpResponse) -> { throw new IllegalArgumentException("文档不存在"); })
            .onStatus(status -> status.isError(),
                (request, httpResponse) -> throwEsError(httpResponse, "ES 文档查询失败"))
            .body(JsonNode.class);
        if (response == null) {
            throw new IllegalStateException("ES 文档查询响应为空");
        }
        return readDocument(response.path("_source"));
    }

    /** 通过 ES Multi Get 一次读取候选原文，避免候选数量增加时产生 N+1 查询。 */
    @Override
    public List<KnowledgeDocument> getByIds(String knowledgeBaseId, List<String> documentIds) {
        if (documentIds == null || documentIds.isEmpty()) {
            return List.of();
        }
        ensureIndex();
        JsonNode response = restClient.post()
            .uri(indexPath() + "/_mget")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("ids", documentIds))
            .retrieve()
            .onStatus(status -> status.isError(), (request, httpResponse) ->
                throwEsError(httpResponse, "ES 文档批量查询失败"))
            .body(JsonNode.class);
        if (response == null) {
            throw new IllegalStateException("ES 文档批量查询响应为空");
        }
        return readFoundDocuments(response, knowledgeBaseId);
    }

    @Override
    public void delete(String knowledgeBaseId, String documentId) {
        ensureIndex();
        restClient.delete()
            .uri(indexPath() + "/_doc/" + documentId + "?refresh=wait_for")
            .retrieve()
            .onStatus(status -> status.value() == 404, (request, response) -> { })
            .onStatus(status -> status.isError(), (request, response) ->
                throwEsError(response, "ES 文档删除失败"))
            .toBodilessEntity();
    }

    private synchronized void ensureIndex() {
        if (initialized.get()) {
            return;
        }
        restClient.put()
            .uri("/_index_template/" + TEMPLATE_NAME)
            .contentType(MediaType.APPLICATION_JSON)
            .body(indexTemplate)
            .retrieve()
            .onStatus(status -> status.isError(), (request, response) ->
                throwEsError(response, "ES 文档模板写入失败"))
            .toBodilessEntity();
        int indexStatus = restClient.head().uri(indexPath())
            .exchange((request, response) -> response.getStatusCode().value());
        if (indexStatus >= 200 && indexStatus < 300) {
            initialized.set(true);
            return;
        }
        if (indexStatus == 404) {
            restClient.put().uri(indexPath()).retrieve()
                .onStatus(status -> status.isError(), (request, response) ->
                    throwEsError(response, "ES 文档索引创建失败"))
                .toBodilessEntity();
            initialized.set(true);
            return;
        }
        throw new IllegalStateException("ES 文档索引检查失败，HTTP 状态码=" + indexStatus);
    }

    private List<KnowledgeDocument> search(Map<String, Object> body) {
        JsonNode response = restClient.post()
            .uri(indexPath() + "/_search")
            .contentType(MediaType.APPLICATION_JSON)
            .body(body)
            .retrieve()
            .onStatus(status -> status.isError(), (request, httpResponse) ->
                throwEsError(httpResponse, "ES 文档列表查询失败"))
            .body(JsonNode.class);
        return readDocuments(response);
    }

    private List<KnowledgeBaseSummary> searchKnowledgeBases(Map<String, Object> body) {
        JsonNode response = restClient.post()
            .uri(indexPath() + "/_search")
            .contentType(MediaType.APPLICATION_JSON)
            .body(body)
            .retrieve()
            .onStatus(status -> status.isError(), (request, httpResponse) ->
                throwEsError(httpResponse, "ES 知识库聚合查询失败"))
            .body(JsonNode.class);
        return readKnowledgeBases(response);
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

    private List<KnowledgeDocument> readDocuments(JsonNode root) {
        List<KnowledgeDocument> documents = new ArrayList<>();
        for (JsonNode hit : root.path("hits").path("hits")) {
            documents.add(readDocument(hit.path("_source")));
        }
        return List.copyOf(documents);
    }

    /** 只返回目标知识库中真实存在的文档，防止同名文档跨知识库污染候选。 */
    private List<KnowledgeDocument> readFoundDocuments(JsonNode root, String knowledgeBaseId) {
        List<KnowledgeDocument> documents = new ArrayList<>();
        for (JsonNode item : root.path("docs")) {
            if (!item.path("found").asBoolean(false)) {
                continue;
            }
            KnowledgeDocument document = readDocument(item.path("_source"));
            if (knowledgeBaseId.equals(document.getKnowledgeBaseId())) {
                documents.add(document);
            }
        }
        return List.copyOf(documents);
    }

    private List<KnowledgeBaseSummary> readKnowledgeBases(JsonNode root) {
        List<KnowledgeBaseSummary> result = new ArrayList<>();
        for (JsonNode bucket : root.path("aggregations").path("knowledgeBases").path("buckets")) {
            result.add(new KnowledgeBaseSummary(bucket.path("key").asText(), bucket.path("doc_count").asLong()));
        }
        return List.copyOf(result);
    }

    private KnowledgeDocument readDocument(JsonNode source) {
        return new KnowledgeDocument(source.path("documentId").asText(), source.path("knowledgeBaseId").asText(),
            source.path("title").asText(), source.path("content").asText(), source.path("sourceUri").asText(),
            source.path("documentVersion").asInt(1), source.path("status").asText(),
            source.path("chunkCount").asInt(), source.path("chunkStrategyVersion").asText(),
            source.path("embeddingModel").asText(), source.path("contentHash").asText(),
            source.path("createdAt").asText(), source.path("updatedAt").asText());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> loadIndexTemplate() {
        try (var inputStream = new ClassPathResource("es/rag-knowledge-document-template.json")
            .getInputStream()) {
            return objectMapper.readValue(inputStream, Map.class);
        } catch (Exception exception) {
            throw new IllegalStateException("读取 ES 文档 Index Template 失败", exception);
        }
    }

    private String indexPath() {
        return "/" + properties.getDocumentIndexName();
    }
}
