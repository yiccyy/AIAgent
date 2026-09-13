package com.aiagent.mcp.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.aiagent.mcp.config.properties.AppProperties.RagClientProperties;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

/** 验证知识答疑和入口定位都通过真实 RAG HTTP 链路。 */
class RagServiceClientTests {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldSearchServiceEntryThroughRealRagService() throws Exception {
        // 1、启动仅用于测试的 RAG 入口接口；2、调用入口定位；3、确认请求和真实响应均来自 RAG 链路。
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        AtomicReference<String> requestBody = new AtomicReference<>();
        server.createContext("/internal/v1/rag/service-entry/search", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = ("{\"query\":\"频道页\",\"knowledgeBaseId\":\"service-description\","
                + "\"recommendedService\":{\"appId\":\"ogv.ogv.app-page\"},"
                + "\"fallbackServices\":[]}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(response);
            }
        });
        server.start();

        try {
            RagClientProperties properties = new RagClientProperties();
            properties.setBaseUrl("http://localhost:" + server.getAddress().getPort());
            RagServiceClient client = new RagServiceClient(properties);
            var result = client.findServiceEntry("频道页猜你喜欢异常", List.of("app-page"));

            assertThat(result.path("recommendedService").path("appId").asText())
                .isEqualTo("ogv.ogv.app-page");
            var request = objectMapper.readTree(requestBody.get());
            assertThat(request.path("problemDescription").asText()).isEqualTo("频道页猜你喜欢异常");
            assertThat(request.path("clues").get(0).asText()).isEqualTo("app-page");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void shouldSearchKnowledgeThroughRealRagService() throws Exception {
        // 1、启动仅用于测试的 RAG HTTP 服务；2、调用知识检索；3、确认请求携带内部知识库标识且未走本地文档。
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        AtomicReference<String> requestBody = new AtomicReference<>();
        server.createContext("/internal/v1/rag/search", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = "{\"query\":\"频道页\",\"items\":[{\"content\":\"ES 结果\"}]}"
                .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(response);
            }
        });
        server.start();

        try {
            RagClientProperties properties = new RagClientProperties();
            properties.setBaseUrl("http://localhost:" + server.getAddress().getPort());
        RagServiceClient client = new RagServiceClient(properties);
            var result = client.search("频道页", 3);

            assertThat(result.path("items")).isNotEmpty();
            assertThat(result.path("items").toString()).contains("ES 结果");
            var request = objectMapper.readTree(requestBody.get());
            assertThat(request.path("knowledgeBaseId").asText()).isEqualTo("service-description");
            assertThat(request.path("topK").asInt()).isEqualTo(3);
        } finally {
            server.stop(0);
        }
    }

}
