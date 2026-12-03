package com.aiagent.mcp.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aiagent.mcp.client.SandboxServiceClient;
import com.aiagent.mcp.client.model.SandboxExecutionResponse;
import com.aiagent.mcp.config.tool.SandboxClientExecutor;
import com.aiagent.mcp.tool.request.ExecutePythonScriptToolRequest;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** 验证脚本工具使用 Harness 元数据构造稳定幂等键。 */
class ExecutePythonScriptToolTests {

    @Test
    void shouldSubmitStableIdempotencyKeyAndReturnOutput() {
        SandboxServiceClient client = mock(SandboxServiceClient.class);
        SandboxClientExecutor executor = mock(SandboxClientExecutor.class);
        when(executor.executeAndWait(any())).thenAnswer(invocation ->
            invocation.getArgument(0, Supplier.class).get());
        SandboxExecutionResponse response = successResponse();
        String key = "a".repeat(64);
        when(client.execute(eq(key), eq("print('ok')"), eq(10))).thenReturn(response);
        ExecutePythonScriptTool tool = new ExecutePythonScriptTool(client, executor);
        ExecutePythonScriptToolRequest request = new ExecutePythonScriptToolRequest();
        request.setSourceCode("print('ok')");

        Map<String, Object> result = tool.execute(request, Map.of("idempotencyKey", key));

        assertThat(result.get("status")).isEqualTo("SUCCESS");
        verify(client).execute(key, "print('ok')", 10);
    }

    @Test
    void shouldRejectRequestWithoutHarnessMetadata() {
        ExecutePythonScriptTool tool = new ExecutePythonScriptTool(
            mock(SandboxServiceClient.class), mock(SandboxClientExecutor.class));
        ExecutePythonScriptToolRequest request = new ExecutePythonScriptToolRequest();
        request.setSourceCode("print('ok')");

        assertThatThrownBy(() -> tool.execute(request, Map.of()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("idempotencyKey");
    }

    private SandboxExecutionResponse successResponse() {
        SandboxExecutionResponse response = new SandboxExecutionResponse();
        response.setExecutionId("execution-1");
        response.setStatus("SUCCESS");
        response.setExitCode(0);
        response.setStandardOutput("ok\n");
        response.setStandardError("");
        return response;
    }
}
