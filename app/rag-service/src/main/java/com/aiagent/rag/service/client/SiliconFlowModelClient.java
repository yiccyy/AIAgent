package com.aiagent.rag.service.client;

import com.aiagent.rag.service.config.properties.AppProperties.SiliconFlowProperties;
import com.aiagent.rag.service.config.http.RagRestClientFactory;
import com.aiagent.rag.service.model.RerankScore;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 硅基流动 OpenAI 兼容接口适配器。
 *
 * <p>执行步骤：1、校验密钥和输入；2、调用模型端点；
 * 3、校验返回结构，转换为内部类型。</p>
 */
@Component
public class SiliconFlowModelClient implements EmbeddingClient, RerankClient {

    private final RestClient restClient;
    private final SiliconFlowProperties properties;
    private final ObjectMapper objectMapper;

    public SiliconFlowModelClient(SiliconFlowProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.restClient = RagRestClientFactory.create(properties.getBaseUrl(), properties.getRequestTimeout());
    }

    @Override
    public List<List<Float>> embed(List<String> texts) {
        validateApiKey();
        validateTexts(texts);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("model", properties.getEmbeddingModel());
        request.put("input", texts);
        JsonNode response = postModelRequest("/embeddings", request, "Embedding");
        if (response == null) {
            throw new IllegalStateException("Embedding 响应为空");
        }
        return parseEmbeddings(response);
    }

    @Override
    public List<RerankScore> rerank(String query, List<String> documents, int topK) {
        validateApiKey();
        if (query == null || query.isBlank() || documents == null || documents.isEmpty()) {
            throw new IllegalArgumentException("Rerank 查询和候选文本不能为空");
        }
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("model", properties.getRerankModel());
        request.put("query", query);
        request.put("documents", documents);
        request.put("top_n", Math.max(1, Math.min(topK, documents.size())));
        request.put("return_documents", false);
        JsonNode response = postModelRequest("/rerank", request, "Reranker");
        if (response == null) {
            throw new IllegalStateException("Reranker 响应为空");
        }
        return parseRerankScores(response);
    }

    /** 调用模型接口并限制响应体大小，保留原 WebClient 的内存保护行为。 */
    private JsonNode postModelRequest(String uri, Map<String, Object> request, String operation) {
        return restClient.post().uri(uri)
            .contentType(MediaType.APPLICATION_JSON)
            .headers(headers -> headers.setBearerAuth(properties.getApiKey()))
            .body(request)
            .exchange((httpRequest, httpResponse) -> {
                if (httpResponse.getStatusCode().isError()) {
                    throwApiError(httpResponse, operation);
                }
                return readJsonResponse(httpResponse, operation);
            });
    }

    /** 读取步骤：1、最多多读一个字节用于判断超限；2、超限立即失败；3、解析 JSON。 */
    private JsonNode readJsonResponse(ClientHttpResponse response, String operation) {
        long maxBytes = properties.getMaxInMemorySize().toBytes();
        if (maxBytes <= 0 || maxBytes >= Integer.MAX_VALUE) {
            throw new IllegalStateException("模型响应大小配置无效");
        }
        try {
            byte[] content = response.getBody().readNBytes((int) maxBytes + 1);
            if (content.length > maxBytes) {
                throw new IllegalStateException(operation + " 响应超过大小限制: " + maxBytes + " 字节");
            }
            return objectMapper.readTree(content);
        } catch (java.io.IOException exception) {
            throw new IllegalStateException(operation + " 响应读取失败", exception);
        }
    }

    private void validateApiKey() {
        if (properties.getApiKey() == null || properties.getApiKey().isBlank()) {
            throw new IllegalStateException("未配置 SILICON_FLOW_API_KEY");
        }
    }

    private void validateTexts(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            throw new IllegalArgumentException("Embedding 文本不能为空");
        }
        if (texts.size() > properties.getEmbeddingBatchSize()) {
            throw new IllegalArgumentException("Embedding 批次超过配置上限");
        }
        if (texts.stream().anyMatch(text -> text == null || text.isBlank())) {
            throw new IllegalArgumentException("Embedding 文本不能包含空值");
        }
    }

    private void throwApiError(ClientHttpResponse response, String operation) {
        try {
            byte[] content = response.getBody().readAllBytes();
            String message = content.length == 0 ? "无响应体"
                : new String(content, java.nio.charset.StandardCharsets.UTF_8);
            throw new IllegalStateException(operation + " 调用失败: " + message);
        } catch (java.io.IOException exception) {
            throw new IllegalStateException(operation + " 调用失败，且无法读取错误响应", exception);
        }
    }

    private List<List<Float>> parseEmbeddings(JsonNode root) {
        JsonNode data = root.path("data");
        if (!data.isArray() || data.isEmpty()) {
            throw new IllegalStateException("Embedding 响应缺少 data");
        }
        List<List<Float>> result = new ArrayList<>();
        for (JsonNode item : data) {
            JsonNode vector = item.path("embedding");
            if (!vector.isArray() || vector.isEmpty()) {
                throw new IllegalStateException("Embedding 响应缺少 embedding");
            }
            List<Float> values = new ArrayList<>();
            for (JsonNode value : vector) {
                values.add((float) value.asDouble());
            }
            result.add(List.copyOf(values));
        }
        return List.copyOf(result);
    }

    private List<RerankScore> parseRerankScores(JsonNode root) {
        JsonNode results = root.path("results");
        if (!results.isArray()) {
            throw new IllegalStateException("Reranker 响应缺少 results");
        }
        List<RerankScore> scores = new ArrayList<>();
        for (JsonNode result : results) {
            scores.add(new RerankScore(result.path("index").asInt(-1),
                result.path("relevance_score").asDouble()));
        }
        return List.copyOf(scores);
    }
}
