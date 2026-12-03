package com.aiagent.agent.web.controller;

import com.aiagent.agent.common.exception.AgentErrorCode;
import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.web.exception.ErrorResponse;

import java.time.Clock;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.support.WebExchangeBindException;
import org.springframework.web.server.ServerWebInputException;

/**
 * Agent 接口统一异常处理器。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    private final Clock clock;

    public GlobalExceptionHandler(Clock clock) {
        this.clock = clock;
    }

    /** 将请求字段校验异常转换为客户端可直接修正的统一错误响应。 */
    @ExceptionHandler(WebExchangeBindException.class)
    public ResponseEntity<ErrorResponse> handleBinding(WebExchangeBindException exception) {
        return buildResponse(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", exception.getFieldErrors().stream()
            .findFirst()
            .map(error -> error.getField() + " " + error.getDefaultMessage())
            .orElse("请求参数不合法"));
    }

    /** Spring MVC 使用该异常承载 @Valid 请求体校验失败，统一返回可修正的 400。 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleMethodArgumentNotValid(MethodArgumentNotValidException exception) {
        String message = exception.getBindingResult().getFieldErrors().stream()
            .findFirst()
            .map(error -> error.getField() + " " + error.getDefaultMessage())
            .orElse("请求参数不合法");
        return buildResponse(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", message);
    }

    /** 将请求体解析失败转换为不暴露底层解析器细节的请求错误。 */
    @ExceptionHandler(ServerWebInputException.class)
    public ResponseEntity<ErrorResponse> handleUnreadableBody(ServerWebInputException exception) {
        return buildResponse(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "请求体无法解析");
    }

    /** Spring MVC 请求体解析失败时不泄露底层解析器信息。 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleUnreadableMvcBody(HttpMessageNotReadableException exception) {
        return buildResponse(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "请求体无法解析");
    }

    /** 将 Agent 业务异常映射为稳定 HTTP 响应，并保留必要的服务端诊断日志。 */
    @ExceptionHandler(AgentException.class)
    public ResponseEntity<ErrorResponse> handleAgentException(AgentException exception) {
        AgentErrorCode errorCode = exception.getErrorCode();
        if (errorCode == AgentErrorCode.DEPENDENCY_UNAVAILABLE) {
            logDependencyFailure(exception);
        } else {
            log.warn("Agent 请求执行失败: {}", exception.getMessage());
        }
        return buildResponse(errorCode.getHttpStatus(), errorCode.getCode(), exception.getMessage());
    }

    /** 处理外部依赖失败，按是否有底层原因选择安全日志级别和响应内容。 */
    private void logDependencyFailure(AgentException exception) {
        if (exception.getCause() == null) {
            log.warn("Agent 外部依赖不可用: {}", exception.getMessage());
            return;
        }
        log.warn("Agent 外部依赖不可用: {}", exception.getMessage(), exception);
    }

    /** 收敛未处理异常，避免内部堆栈泄露给客户端并保证接口返回统一错误。 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception exception) {
        log.error("Agent 运行发生未处理异常", exception);
        return buildResponse(HttpStatus.INTERNAL_SERVER_ERROR, "AGENT_INTERNAL_ERROR", "Agent 任务执行失败");
    }

    /** 构造统一错误响应对象，并使用指定 HTTP 状态码返回客户端。 */
    private ResponseEntity<ErrorResponse> buildResponse(HttpStatus status, String code, String message) {
        ErrorResponse response = ErrorResponse.builder().code(code).message(message).timestamp(clock.instant()).build();
        return ResponseEntity.status(status).body(response);
    }
}
