package com.aiagent.agent.tool.service;

import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.tool.constant.ToolResultDescriptionConstants;
import com.aiagent.agent.tool.model.ToolErrorType;
import com.aiagent.agent.tool.model.ToolExecutionFailure;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.web.reactive.function.client.WebClientResponseException;

/**
 * 验证工具异常分析规则不会依赖自然语言错误文案。
 */
class ToolExecutionErrorAnalyzerTests {

    private ToolExecutionErrorAnalyzer errorAnalyzer;

    @BeforeEach
    void setUp() {
        // 1、创建默认工具配置；2、组装待测试的错误分析器。
        errorAnalyzer = new ToolExecutionErrorAnalyzer(new ToolCallProperties());
    }

    @Test
    void shouldAnalyzeRateLimitAndServerErrorsAsRetryable() {
        // 1、构造 429 和 503 异常；2、分析错误；3、验证都允许有限重试。
        ToolExecutionFailure rateLimited = errorAnalyzer.analyze(httpException(429));
        ToolExecutionFailure unavailable = errorAnalyzer.analyze(httpException(503));

        assertThat(rateLimited.errorType()).isEqualTo(ToolErrorType.RATE_LIMITED);
        assertThat(rateLimited.retryable()).isTrue();
        assertThat(unavailable.errorType()).isEqualTo(ToolErrorType.TEMPORARY_UNAVAILABLE);
        assertThat(unavailable.retryable()).isTrue();
    }

    @Test
    void shouldAnalyzePermissionErrorAsNotRetryable() {
        // 1、构造权限错误；2、分析错误；3、验证不会自动重试。
        ToolExecutionFailure failure = errorAnalyzer.analyze(httpException(403));

        assertThat(failure.errorType()).isEqualTo(ToolErrorType.PERMISSION_DENIED);
        assertThat(failure.retryable()).isFalse();
    }

    @Test
    void shouldAnalyzeMcpProtocolErrorsByStableCode() {
        // 1、构造参数和内部协议错误；2、分析错误；3、验证分别采用确定性重试策略。
        ToolExecutionFailure invalidArguments = errorAnalyzer.analyze(mcpError(
            McpSchema.ErrorCodes.INVALID_PARAMS, "invalid arguments"));
        ToolExecutionFailure internalError = errorAnalyzer.analyze(mcpError(
            McpSchema.ErrorCodes.INTERNAL_ERROR, "internal error"));

        assertThat(invalidArguments.errorType()).isEqualTo(ToolErrorType.INVALID_ARGUMENTS);
        assertThat(invalidArguments.retryable()).isFalse();
        assertThat(internalError.errorType()).isEqualTo(ToolErrorType.TEMPORARY_UNAVAILABLE);
        assertThat(internalError.retryable()).isTrue();
    }

    @Test
    void shouldKeepUnknownExceptionNotRetryable() {
        // 1、构造无法识别的运行时异常；2、分析错误；3、验证使用保守策略。
        ToolExecutionFailure failure = errorAnalyzer.analyze(new IllegalStateException("unknown"));

        assertThat(failure.errorType()).isEqualTo(ToolErrorType.UNKNOWN);
        assertThat(failure.retryable()).isFalse();
        assertThat(failure.message()).isEqualTo(
            com.aiagent.agent.tool.constant.ToolResultDescriptionConstants.UNKNOWN);
    }

    /**
     * 构造步骤：1. 接收 HTTP 状态；2. 创建无响应体的 WebClient 异常。
     */
    private WebClientResponseException httpException(int statusCode) {
        return WebClientResponseException.create(statusCode, "status", HttpHeaders.EMPTY, new byte[0],
            StandardCharsets.UTF_8);
    }

    /**
     * 构造步骤：1. 接收 JSON-RPC 错误信息；2. 包装为 MCP 协议异常。
     */
    private McpError mcpError(int code, String message) {
        return new McpError(new McpSchema.JSONRPCResponse.JSONRPCError(code, message));
    }
}
