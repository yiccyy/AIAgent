package com.aiagent.agent.tool.service;

import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.tool.constant.ToolResultDescriptionConstants;
import com.aiagent.agent.tool.model.ToolErrorType;
import com.aiagent.agent.tool.model.ToolExecutionFailure;

import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpTransportException;
import io.modelcontextprotocol.spec.McpTransportSessionClosedException;
import io.modelcontextprotocol.spec.McpTransportSessionNotFoundException;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.TimeoutException;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

/**
 * 将框架和 MCP 异常归一化为有限的工具错误类型。
 */
@Component
@RequiredArgsConstructor
public class ToolExecutionErrorAnalyzer {

    private final ToolCallProperties properties;

    /** 将异构异常转换为有限错误类型，并据此决定是否允许自动重试。 */
    public ToolExecutionFailure analyze(Throwable throwable) {
        if (hasCause(throwable, TimeoutException.class) || hasCause(throwable, SocketTimeoutException.class)) {
            return createFailure(ToolErrorType.TIMEOUT, true, null);
        }
        WebClientResponseException responseException = findCause(throwable, WebClientResponseException.class);
        if (responseException != null) {
            return analyzeHttpStatus(responseException.getStatusCode().value());
        }
        McpError mcpError = findCause(throwable, McpError.class);
        if (mcpError != null) {
            return analyzeMcpError(mcpError);
        }
        if (isTransportFailure(throwable)) {
            return createFailure(ToolErrorType.TRANSPORT_UNCERTAIN, true, null);
        }
        if (hasCause(throwable, ToolExecutionException.class)) {
            return createFailure(ToolErrorType.TOOL_EXECUTION_ERROR, false, getRootMessage(throwable));
        }
        return createFailure(ToolErrorType.UNKNOWN, false, null);
    }

    /** 按 HTTP 状态区分限流、权限、临时故障和未知故障，避免错误重试策略失真。 */
    private ToolExecutionFailure analyzeHttpStatus(int statusCode) {
        if (statusCode == 429) {
            return createFailure(ToolErrorType.RATE_LIMITED, true, null);
        }
        if (statusCode == 401 || statusCode == 403) {
            return createFailure(ToolErrorType.PERMISSION_DENIED, false, null);
        }
        if (statusCode >= 500) {
            // 写操作可能已在下游生效，5xx 只表示响应不可信。
            return createFailure(ToolErrorType.TRANSPORT_UNCERTAIN, true, null);
        }
        return createFailure(ToolErrorType.UNKNOWN, false, null);
    }

    /** 按 MCP JSON-RPC 错误码区分参数错误、工具不存在和服务端内部故障。 */
    private ToolExecutionFailure analyzeMcpError(McpError mcpError) {
        McpSchema.JSONRPCResponse.JSONRPCError rpcError = mcpError.getJsonRpcError();
        if (rpcError == null || rpcError.code() == null) {
            return createFailure(ToolErrorType.UNKNOWN, false, null);
        }
        return switch (rpcError.code()) {
            case McpSchema.ErrorCodes.INVALID_PARAMS ->
                createFailure(ToolErrorType.INVALID_ARGUMENTS, false, rpcError.message());
            case McpSchema.ErrorCodes.METHOD_NOT_FOUND ->
                createFailure(ToolErrorType.TOOL_NOT_FOUND, false, rpcError.message());
            case McpSchema.ErrorCodes.INTERNAL_ERROR ->
                createFailure(ToolErrorType.TRANSPORT_UNCERTAIN, true, null);
            default -> createFailure(ToolErrorType.UNKNOWN, false, null);
        };
    }

    /** 判断远程连接是否在结果确认前失败，用于将调用保守标记为可重试的传输异常。 */
    private boolean isTransportFailure(Throwable throwable) {
        return hasCause(throwable, McpTransportException.class)
            || hasCause(throwable, McpTransportSessionClosedException.class)
            || hasCause(throwable, McpTransportSessionNotFoundException.class)
            || hasCause(throwable, WebClientRequestException.class)
            || hasCause(throwable, IOException.class);
    }

    /** 构造带有安全描述和重试标识的统一工具失败结果。 */
    private ToolExecutionFailure createFailure(ToolErrorType errorType, boolean retryable, String detail) {
        String message = detail == null || detail.isBlank()
            ? ToolResultDescriptionConstants.fromErrorType(errorType) : sanitizeMessage(detail);
        return new ToolExecutionFailure(errorType, retryable, message);
    }

    /** 清理远程异常文本并限制长度，避免内部堆栈或超长错误进入模型上下文。 */
    private String sanitizeMessage(String message) {
        String compactMessage = message.replaceAll("\\s+", " ").trim();
        int maxLength = properties.getMaxErrorMessageCharacters();
        return compactMessage.length() <= maxLength ? compactMessage : compactMessage.substring(0, maxLength);
    }

    /** 沿异常原因链查找指定类型，兼容 Reactor 和框架包装后的真实异常。 */
    private <T extends Throwable> T findCause(Throwable throwable, Class<T> causeType) {
        Throwable current = throwable;
        while (current != null) {
            if (causeType.isInstance(current)) {
                return causeType.cast(current);
            }
            current = current.getCause();
        }
        return null;
    }

    /** 判断异常链中是否包含指定类型，避免调用方重复实现原因链遍历。 */
    private boolean hasCause(Throwable throwable, Class<? extends Throwable> causeType) {
        return findCause(throwable, causeType) != null;
    }

    /** 提取最底层异常消息，供业务错误清理逻辑生成可安全展示的描述。 */
    private String getRootMessage(Throwable throwable) {
        Throwable rootCause = throwable;
        while (rootCause.getCause() != null) {
            rootCause = rootCause.getCause();
        }
        return rootCause.getMessage();
    }
}
