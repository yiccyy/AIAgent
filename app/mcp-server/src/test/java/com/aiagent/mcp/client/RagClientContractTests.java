package com.aiagent.mcp.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.aiagent.mcp.config.properties.AppProperties.RagClientProperties;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

/** 不监听网络的 RAG HTTP 契约校验，真实客户端负责请求序列化、身份与错误映射。 */
class RagClientContractTests {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void shouldSerializeKnowledgeRequestAndForwardTrustedIdentity() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RagServiceClient client = new RagServiceClient(new RagClientProperties(), builder);
        server.expect(requestTo("http://localhost:8201/internal/v1/rag/search")).andExpect(method(HttpMethod.POST))
            .andExpect(header("X-Tenant-Id", "tenant-a")).andExpect(header("X-User-Id", "user-a"))
            .andExpect(request -> {
                var body = mapper.readTree(((MockClientHttpRequest) request).getBodyAsString());
                assertThat(body.path("knowledgeBaseId").asText()).isEqualTo("service-description");
                assertThat(body.path("query").asText()).isEqualTo("播放器网关依赖");
                assertThat(body.path("topK").asInt()).isEqualTo(3);
            }).andRespond(withSuccess("{\"items\":[{\"content\":\"检索结果\"}]}", MediaType.APPLICATION_JSON));
        try (McpUserContext ignored = McpUserContext.open(Map.of("tenantId", "tenant-a", "userId", "user-a"))) {
            assertThat(client.search("播放器网关依赖", 3).path("items").size()).isEqualTo(1);
        }
        server.verify();
    }

    @Test
    void shouldSerializeEntryRequestAndNotRetainPreviousUser() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RagServiceClient client = new RagServiceClient(new RagClientProperties(), builder);
        for (String user : List.of("user-a", "user-b")) {
            server.expect(requestTo("http://localhost:8201/internal/v1/rag/service-entry/search"))
                .andExpect(header("X-User-Id", user)).andExpect(request -> {
                    var body = mapper.readTree(((MockClientHttpRequest) request).getBodyAsString());
                    assertThat(body.path("problemDescription").asText()).isEqualTo("播放页空白");
                    assertThat(body.path("clues").get(0).asText()).isEqualTo("/pgc/view/v2/app/season");
                }).andRespond(withSuccess("{\"recommendedService\":{\"appId\":\"open.bangumi.view-gateway\"}}",
                    MediaType.APPLICATION_JSON));
        }
        for (String user : List.of("user-a", "user-b")) {
            try (McpUserContext ignored = McpUserContext.open(Map.of("tenantId", "tenant", "userId", user))) {
                assertThat(client.findServiceEntry("播放页空白", List.of("/pgc/view/v2/app/season"))
                    .path("recommendedService").path("appId").asText()).isEqualTo("open.bangumi.view-gateway");
            }
        }
        server.verify();
    }

    @Test
    void shouldFailOnRagErrorAndEmptyResponse() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RagServiceClient client = new RagServiceClient(new RagClientProperties(), builder);
        server.expect(requestTo("http://localhost:8201/internal/v1/rag/search")).andRespond(withServerError());
        server.expect(requestTo("http://localhost:8201/internal/v1/rag/search"))
            .andRespond(withSuccess("", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.search("test", 3)).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("RAG 检索失败");
        assertThatThrownBy(() -> client.search("test", 3)).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("响应为空");
        server.verify();
    }
}
