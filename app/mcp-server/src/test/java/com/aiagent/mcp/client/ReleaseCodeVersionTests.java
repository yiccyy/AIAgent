package com.aiagent.mcp.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.aiagent.mcp.code.CodeReadService;
import com.aiagent.mcp.code.MockCodeRepositoryGateway;
import com.aiagent.mcp.config.properties.AppProperties.CodeReadProperties;
import com.aiagent.mcp.config.properties.AppProperties.DevopsClientProperties;
import com.aiagent.mcp.config.tool.CodeReadExecutor;
import com.aiagent.mcp.tool.request.QueryServiceReleaseHistoryToolRequest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 验证发布记录能够补齐后续代码搜索所需的不可变版本信息。 */
class ReleaseCodeVersionTests {

    @Test
    void shouldEnrichMockReleaseWithRepositoryAndCommitId() {
        ObjectMapper objectMapper = new ObjectMapper();
        CodeReadProperties codeProperties = new CodeReadProperties();
        try (CodeReadExecutor executor = new CodeReadExecutor(codeProperties, new SimpleMeterRegistry())) {
            CodeReadService codeReadService = new CodeReadService(
                new MockCodeRepositoryGateway(objectMapper), executor, codeProperties);
            DevopsMcpClient client = new DevopsMcpClient(new DevopsClientProperties(), objectMapper,
                new DevopsMockDataService(objectMapper), codeReadService);
            QueryServiceReleaseHistoryToolRequest request = request();

            JsonNode deployments = client.queryReleaseHistory(request).at("/data/deployments");

            assertThat(deployments).hasSize(2);
            JsonNode baseline = findByColor(deployments, "baseline");
            assertThat(baseline.path("repositoryId").asText()).isEqualTo("ogv-season");
            assertThat(baseline.path("imageVersion").asText()).isEqualTo("2026.07.14-rc3");
            assertThat(baseline.path("commitId").asText())
                .isEqualTo("efdc10d5b5786b07594e231a8318181fad22a9e3");
        }
    }

    private QueryServiceReleaseHistoryToolRequest request() {
        QueryServiceReleaseHistoryToolRequest request = new QueryServiceReleaseHistoryToolRequest();
        request.setAppId("open.bangumi.view-gateway");
        request.setEnv("uat");
        request.setColor("");
        request.setFromTime("now-1h");
        request.setToTime("now");
        return request;
    }

    private JsonNode findByColor(JsonNode deployments, String color) {
        for (JsonNode deployment : deployments) {
            if (color.equals(deployment.path("color").asText())) {
                return deployment;
            }
        }
        throw new AssertionError("未找到指定染色发布记录: " + color);
    }
}
