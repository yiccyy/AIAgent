package com.aiagent.mcp.client;

import com.aiagent.mcp.config.properties.AppProperties.RagClientProperties;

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
 * RAG 服务内部客户端，统一通过 rag-service 访问知识库检索链路。
 */
@Component
public class RagServiceClient {

    private static final String SEARCH_PATH = "/internal/v1/rag/search";
    private static final String SERVICE_ENTRY_SEARCH_PATH = "/internal/v1/rag/service-entry/search";

    /** 指向 rag-service 的 HTTP 客户端，不承载检索业务逻辑。 */
    private final RestClient restClient;
    /** 知识答疑使用的服务端知识库标识，不通过 MCP 工具参数暴露给模型。 */
    private final String knowledgeBaseId;

    @org.springframework.beans.factory.annotation.Autowired
    public RagServiceClient(RagClientProperties properties) {
        this(properties, defaultBuilder(properties));
    }

    /** 共享相同请求组装逻辑，允许包内契约测试使用不监听端口的 HTTP 请求工厂。 */
    RagServiceClient(RagClientProperties properties, RestClient.Builder builder) {
        this.knowledgeBaseId = properties.getKnowledgeBaseId();
        // 每次请求临时读取 MCP 身份，不能把某个用户保存在共享 RestClient 默认头中。
        this.restClient = builder.baseUrl(properties.getBaseUrl())
            .requestInterceptor((request, body, execution) -> {
                McpUserContext.applyHeaders(request.getHeaders());
                return execution.execute(request, body);
            }).build();
    }

    /** 正常运行仍使用原有连接、读取超时，不由测试路径修改默认网络行为。 */
    private static RestClient.Builder defaultBuilder(RagClientProperties properties) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(properties.getRequestTimeout());
        requestFactory.setReadTimeout(properties.getRequestTimeout());
        return RestClient.builder().requestFactory(requestFactory);
    }

    /** 调用真实 rag-service 完成知识检索，并把下游结果转换为 MCP 工具可使用的 JSON。
     * 执行步骤：1、注入服务端配置的知识库标识；2、调用真实 RAG 检索接口；3、返回结构化结果。
     * 知识库查询统一使用 ES 索引中的 Chunk，避免不同知识库能力出现链路不一致。 */
    public JsonNode search(String query, Integer topK) {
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

    /** 调用入口服务专用检索，由 RAG 服务完成知识库检索、排序和候选组装。 */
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

    /** 将 RAG HTTP 错误转换为 MCP 工具可以识别的异常。 */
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
