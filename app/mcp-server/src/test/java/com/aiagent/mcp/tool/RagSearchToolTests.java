package com.aiagent.mcp.tool;

import com.aiagent.mcp.client.RagServiceClient;
import com.aiagent.mcp.tool.constant.ToolResultConstants;
import com.aiagent.mcp.tool.request.RagSearchToolRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

/**
 * 验证 RAG 工具根据真实 items 数据生成结构化状态。
 */
class RagSearchToolTests {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldReturnSuccessNoDataWithEmptyStructuredResult() throws Exception {
        // 1、模拟 RAG 明确返回空 items；2、执行工具适配；
        // 3、验证无数据不是失败也不是 null。
        RagServiceClient client = mock(RagServiceClient.class);
        when(client.search("问题", 3)).thenReturn(
            objectMapper.readTree("{\"query\":\"问题\",\"knowledgeBaseId\":\"service-description\",\"items\":[]}"));
        RagSearchTool tool = new RagSearchTool(client);

        RagSearchToolRequest request = new RagSearchToolRequest();
        request.setQuery("问题");
        request.setTopK(3);

        Map<String, Object> envelope = tool.execute(request);

        assertThat(envelope).containsEntry("status", ToolResultConstants.SUCCESS_NO_DATA)
            .containsEntry("description", ToolResultConstants.NO_DATA);
        assertThat(envelope.get("result")).isEqualTo(Map.of());
    }

    @Test
    void shouldHideKnowledgeBaseIdFromToolResult() throws Exception {
        // 1、模拟带知识库标识的检索结果；2、执行工具适配；3、确认内部路由字段不会回填模型上下文。
        RagServiceClient client = mock(RagServiceClient.class);
        when(client.search("问题", 3)).thenReturn(objectMapper.readTree(
            "{\"query\":\"问题\",\"knowledgeBaseId\":\"service-description\","
                + "\"items\":[{\"content\":\"资料\"}]}"));
        RagSearchTool tool = new RagSearchTool(client);

        RagSearchToolRequest request = new RagSearchToolRequest();
        request.setQuery("问题");
        request.setTopK(3);

        Map<String, Object> envelope = tool.execute(request);

        assertThat(envelope.get("result").toString()).doesNotContain("knowledgeBaseId");
        assertThat(envelope.get("result").toString()).contains("资料");
    }
}
