package com.aiagent.mcp.tool;

import com.aiagent.mcp.client.RagServiceClient;
import com.aiagent.mcp.tool.constant.ToolResultConstants;
import com.aiagent.mcp.tool.request.FindServiceEntryToolRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

/**
 * 验证入口服务工具把专用 RAG 响应转换为统一 MCP 结果协议。
 */
class FindServiceEntryToolTests {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldReturnServiceEntryCandidates() throws Exception {
        // 1、模拟结构化入口候选；2、执行 MCP 工具；3、验证参数透传和成功状态。
        RagServiceClient client = mock(RagServiceClient.class);
        when(client.findServiceEntry("视频无法播放", List.of("epid=100"))).thenReturn(objectMapper.readTree(
            "{\"recommendedService\":{\"appId\":\"main.bangumi.player-gateway\"},"
                + "\"fallbackServices\":[]}"));
        FindServiceEntryTool tool = new FindServiceEntryTool(client);

        FindServiceEntryToolRequest request = new FindServiceEntryToolRequest();
        request.setProblemDescription("视频无法播放");
        request.setClues(List.of("epid=100"));

        Map<String, Object> result = tool.execute(request);

        assertThat(result).containsEntry("status", ToolResultConstants.SUCCESS)
            .containsEntry("description", "已找到入口服务候选");
        verify(client).findServiceEntry("视频无法播放", List.of("epid=100"));
    }
}
