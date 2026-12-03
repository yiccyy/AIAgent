package com.aiagent.agent.web.controller;

import com.aiagent.agent.web.exception.ErrorResponse;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 验证 Spring MVC 校验失败不会被错误映射成 500。 */
class GlobalExceptionHandlerTests {

    @Test
    void shouldMapMvcValidationFailureToBadRequest() {
        BindingResult bindingResult = mock(BindingResult.class);
        when(bindingResult.getFieldErrors()).thenReturn(List.of(
            new FieldError("request", "content", "不能为空")));
        MethodArgumentNotValidException exception = new MethodArgumentNotValidException(
            mock(MethodParameter.class), bindingResult);

        GlobalExceptionHandler handler = new GlobalExceptionHandler(
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        var response = handler.handleMethodArgumentNotValid(exception);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        ErrorResponse body = response.getBody();
        assertThat(body.getCode()).isEqualTo("INVALID_REQUEST");
        assertThat(body.getMessage()).isEqualTo("content 不能为空");
    }
}
