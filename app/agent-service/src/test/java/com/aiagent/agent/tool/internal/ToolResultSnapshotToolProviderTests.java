package com.aiagent.agent.tool.internal;

import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.tool.model.PreparedToolExecution;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolDefinition;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.service.ToolResultSnapshotReadResult;
import com.aiagent.agent.tool.service.ToolResultSnapshotReader;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

/** 验证快照索引工具的分页参数校验和模型可见结果。 */
class ToolResultSnapshotToolProviderTests {

    private ToolResultSnapshotReader snapshotReader;
    private ToolResultSnapshotToolProvider provider;

    @BeforeEach
    void setUp() {
        snapshotReader = mock(ToolResultSnapshotReader.class);
        provider = new ToolResultSnapshotToolProvider(snapshotReader, new ToolCallProperties(),
            new ObjectMapper());
    }

    @Test
    void shouldReadSnapshotByKeyAndReturnPageMetadata() {
        // 1、模拟 KV 按 key 返回结果片段；2、调用模型可见的回读工具；3、验证分页和完整性字段。
        when(snapshotReader.read(eq("task-1"), any()))
            .thenReturn(ToolResultSnapshotReadResult.found("{\"row\":1}", 0, -1, 12, "hash-1"));

        ToolExecutionResult result = provider.runTool("task-1", execution(
            "{\"snapshotKey\":\"task-1/tool-call-1\",\"offset\":0,\"limit\":1024}"));

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getResult().path("content").asText()).isEqualTo("{\"row\":1}");
        assertThat(result.getResult().path("resultComplete").asBoolean()).isTrue();
        assertThat(result.getResult().path("contentHash").asText()).isEqualTo("hash-1");
    }

    /** 根据回读工具定义构造已经通过前置校验的执行计划。 */
    private PreparedToolExecution execution(String arguments) {
        ToolDefinition definition = provider.getTools().get(0);
        ToolCall call = new ToolCall("call-read", "function", definition.name(), arguments);
        return PreparedToolExecution.executable(call, (input, context) -> definition.name(), arguments,
            "schema-hash");
    }
}
