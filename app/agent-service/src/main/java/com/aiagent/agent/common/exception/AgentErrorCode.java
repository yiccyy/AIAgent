package com.aiagent.agent.common.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * Agent 对外错误码与 HTTP 状态映射。
 */
@Getter
@RequiredArgsConstructor
public enum AgentErrorCode {

    INVALID_REQUEST("INVALID_REQUEST", HttpStatus.BAD_REQUEST),
    UNAUTHORIZED("UNAUTHORIZED", HttpStatus.UNAUTHORIZED),
    NOT_FOUND("NOT_FOUND", HttpStatus.NOT_FOUND),
    CONFLICT("CONFLICT", HttpStatus.CONFLICT),
    MODEL_PROTOCOL_FAILURE("AGENT_MODEL_PROTOCOL_FAILURE", HttpStatus.BAD_GATEWAY),
    DEPENDENCY_UNAVAILABLE("AGENT_DEPENDENCY_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE),
    TOOL_CALL_LIMIT_EXCEEDED("AGENT_TOOL_CALL_LIMIT_EXCEEDED", HttpStatus.BAD_GATEWAY);

    private final String code;
    private final HttpStatus httpStatus;
}
