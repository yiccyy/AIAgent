package com.aiagent.mcp.client;

import com.aiagent.mcp.config.properties.AppProperties.RagClientProperties;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

/**
 * RAG 服务内部客户端，只负责传输协议和超时控制，不实现检索逻辑。
 */
@Component
public class RagServiceClient {

    private static final String SEARCH_PATH = "/internal/v1/rag/search";
    private static final String SERVICE_ENTRY_SEARCH_PATH = "/internal/v1/rag/service-entry/search";

    /** 指向 rag-service 的 HTTP 客户端，不承载检索业务逻辑。 */
    private final RestClient restClient;
    /** 单次 RAG RPC 最大等待时间，超时后由上层映射为 UNKNOWN。 */
    private final Duration requestTimeout;

    public RagServiceClient(RagClientProperties properties) {
        this.requestTimeout = properties.getRequestTimeout();
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(requestTimeout);
        requestFactory.setReadTimeout(requestTimeout);
        this.restClient = RestClient.builder().baseUrl(properties.getBaseUrl())
            .requestFactory(requestFactory).build();
    }

    /** 调用 rag-service 完成知识检索，并把下游结果转换为 MCP 工具可使用的 JSON。 */
    public JsonNode search(String query, String knowledgeBaseId, Integer topK) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("query", query);
        request.put("knowledgeBaseId", knowledgeBaseId);
        request.put("topK", topK);
        request.put("filters", Map.of());
        JsonNode response = restClient.post()
            .uri(SEARCH_PATH)
            .contentType(MediaType.APPLICATION_JSON)
            .body(request)
            .retrieve()
            .onStatus(status -> status.isError(), (httpRequest, httpResponse) ->
                throwRagError(httpResponse))
            .body(JsonNode.class);
        if (response == null) {
            throw new IllegalStateException("RAG 检索响应为空");
        }
        return response;
    }

    /** 调用入口服务专用检索，知识库选择和 appId 解析由 RAG 服务负责。 */
    public JsonNode findServiceEntry(String problemDescription, List<String> clues) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("problemDescription", problemDescription);
        request.put("clues", clues == null ? List.of() : List.copyOf(clues));
        JsonNode response = restClient.post()
            .uri(SERVICE_ENTRY_SEARCH_PATH)
            .contentType(MediaType.APPLICATION_JSON)
            .body(request)
            .retrieve()
            .onStatus(status -> status.isError(), (httpRequest, httpResponse) ->
                throwRagError(httpResponse))
            .body(JsonNode.class);
        if (response == null) {
            throw new IllegalStateException("入口服务检索响应为空");
        }
        return response;
    }

    /** 将 RAG HTTP 错误转换为 MCP 工具可以识别的同步异常。 */
    private void throwRagError(ClientHttpResponse response) {
        try {
            byte[] content = response.getBody().readAllBytes();
            String message = content.length == 0 ? "RAG 服务返回错误"
                : new String(content, java.nio.charset.StandardCharsets.UTF_8);
            throw new IllegalStateException("RAG 检索失败: " + message);
        } catch (java.io.IOException exception) {
            throw new IllegalStateException("RAG 检索失败，且无法读取错误响应", exception);
        }
    }
}
