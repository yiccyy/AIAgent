package com.aiagent.agent.web.exception;

import java.time.Instant;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;

/**
 * 统一错误响应，避免将内部异常堆栈暴露给调用方。
 */
@Getter
@Builder
@AllArgsConstructor
public class ErrorResponse {

    private final String code;
    private final String message;
    private final Instant timestamp;
}
