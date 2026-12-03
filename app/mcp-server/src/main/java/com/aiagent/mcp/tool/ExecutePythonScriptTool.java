package com.aiagent.mcp.tool;

import com.aiagent.mcp.client.SandboxServiceClient;
import com.aiagent.mcp.client.model.SandboxExecutionResponse;
import com.aiagent.mcp.config.tool.SandboxClientExecutor;
import com.aiagent.mcp.tool.constant.ToolResultConstants;
import com.aiagent.mcp.tool.request.ExecutePythonScriptToolRequest;
import com.aiagent.mcp.tool.specification.McpToolHandler;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 将 Python 代码提交到独立沙箱服务执行，MCP 进程不直接启动任何脚本。 */
@Component
public class ExecutePythonScriptTool implements McpToolHandler<ExecutePythonScriptToolRequest> {

    private static final String TOOL_NAME = "sandbox.execute_python";
    private static final String TOOL_DESCRIPTION =
        "在无网络、只读文件系统和受限资源的隔离沙箱中执行 Python 代码";

    private final SandboxServiceClient sandboxServiceClient;
    private final SandboxClientExecutor sandboxClientExecutor;

    public ExecutePythonScriptTool(SandboxServiceClient sandboxServiceClient,
        SandboxClientExecutor sandboxClientExecutor) {
        this.sandboxServiceClient = sandboxServiceClient;
        this.sandboxClientExecutor = sandboxClientExecutor;
    }

    @Override
    public String getToolName() {
        return TOOL_NAME;
    }

    @Override
    public String getToolDescription() {
        return TOOL_DESCRIPTION;
    }

    @Override
    public Class<ExecutePythonScriptToolRequest> getRequestType() {
        return ExecutePythonScriptToolRequest.class;
    }

    /** 缺少 Harness 元数据时拒绝执行，避免生成无法恢复和去重的沙箱任务。 */
    @Override
    public Map<String, Object> execute(ExecutePythonScriptToolRequest request) {
        throw new IllegalArgumentException("沙箱工具必须携带任务和工具调用标识");
    }

    /**
     * 1、校验模型参数和系统元数据；2、在线程池中等待沙箱终态；
     * 3、转换标准工具结果。
     */
    @Override
    public Map<String, Object> execute(ExecutePythonScriptToolRequest request,
        Map<String, Object> metadata) {
        String sourceCode = requiredText(request.getSourceCode(), "sourceCode");
        int timeoutSeconds = request.getTimeoutSeconds() == null ? 10 : request.getTimeoutSeconds();
        if (timeoutSeconds < 1 || timeoutSeconds > 30) {
            throw new IllegalArgumentException("timeoutSeconds 必须在 1 到 30 之间");
        }
        String idempotencyKey = requiredMetadata(metadata, "idempotencyKey");
        SandboxExecutionResponse response = sandboxClientExecutor.executeAndWait(() ->
            sandboxServiceClient.execute(idempotencyKey, sourceCode, timeoutSeconds));
        return resultEnvelope(response);
    }

    private Map<String, Object> resultEnvelope(SandboxExecutionResponse response) {
        if ("SUCCESS".equals(response.getStatus())) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("executionId", response.getExecutionId());
            result.put("exitCode", response.getExitCode());
            result.put("standardOutput", valueOrEmpty(response.getStandardOutput()));
            result.put("standardError", valueOrEmpty(response.getStandardError()));
            return envelope(ToolResultConstants.SUCCESS, ToolResultConstants.EXECUTION_SUCCEEDED, result);
        }
        if ("UNKNOWN".equals(response.getStatus())) {
            return envelope(ToolResultConstants.UNKNOWN, description(response), null);
        }
        if ("REJECTED".equals(response.getStatus())) {
            return envelope(ToolResultConstants.REJECTED, description(response), null);
        }
        return envelope(ToolResultConstants.FAILED, description(response), null);
    }

    private Map<String, Object> envelope(String status, String description, Object result) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("status", status);
        envelope.put("description", description);
        envelope.put("result", result);
        return envelope;
    }

    private String description(SandboxExecutionResponse response) {
        String reason = response.getFailureReason();
        return reason == null || reason.isBlank() ? "沙箱脚本执行失败" : reason;
    }

    private String requiredText(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " 不能为空");
        }
        return value;
    }

    private String requiredMetadata(Map<String, Object> metadata, String name) {
        Object value = metadata == null ? null : metadata.get(name);
        return requiredText(value == null ? null : String.valueOf(value), name);
    }

    private String valueOrEmpty(String value) {
        return value == null ? "" : value;
    }
}
