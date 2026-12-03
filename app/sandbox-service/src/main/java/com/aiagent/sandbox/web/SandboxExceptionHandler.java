package com.aiagent.sandbox.web;

import com.aiagent.sandbox.service.IdempotencyConflictException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 将参数错误和幂等冲突转换为明确 HTTP 语义。 */
@RestControllerAdvice
public class SandboxExceptionHandler {

    @ExceptionHandler(IdempotencyConflictException.class)
    public ResponseEntity<SandboxErrorResponse> handleConflict(IdempotencyConflictException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
            .body(new SandboxErrorResponse("IDEMPOTENCY_CONFLICT", exception.getMessage()));
    }

    @ExceptionHandler({IllegalArgumentException.class, MethodArgumentNotValidException.class})
    public ResponseEntity<SandboxErrorResponse> handleBadRequest(Exception exception) {
        return ResponseEntity.badRequest().body(new SandboxErrorResponse("INVALID_REQUEST", exception.getMessage()));
    }
}
