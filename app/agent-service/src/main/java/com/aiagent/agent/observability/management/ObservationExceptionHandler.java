package com.aiagent.agent.observability.management;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 管理错误协议独立于普通业务错误，始终禁止缓存和泄露底层异常。 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = ObservationController.class)
@Slf4j
public class ObservationExceptionHandler {
    private ObservationAuthService auth;
    private ObservationQueryExecutor executor;
    private MeterRegistry registry;

    /** 可选注入保持观测关闭和独立测试场景可用，实际应用所有审计仍走具名有界线程池。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAudit(ObservationAuthService auth, ObservationQueryExecutor executor, MeterRegistry registry) {
        this.auth = auth;
        this.executor = executor;
        this.registry = registry;
    }

    /** 返回可识别的管理错误码和安全说明。 */
    @ExceptionHandler(ObservationException.class)
    public ResponseEntity<?> expected(ObservationException exception, HttpServletRequest request) {
        return error(exception.getStatus(), exception.getCode(), exception.getMessage(), request);
    }

    @ExceptionHandler({MethodArgumentNotValidException.class,
        org.springframework.http.converter.HttpMessageNotReadableException.class,
        org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})
    /** 无效请求只返回参数分类，不暴露绑定异常中的原文。 */
    public ResponseEntity<?> invalid(Exception exception, HttpServletRequest request) {
        return error(400, "OBS_INVALID_REQUEST", "请求参数不合法", request);
    }

    /** 未知内部异常统一返回来源不可用，隐藏底层实现细节。 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<?> unavailable(Exception exception, HttpServletRequest request) {
        return error(503, "OBS_SOURCE_UNAVAILABLE", "观测数据源暂时不可用，请稍后重试", request);
    }

    /** 错误响应禁止缓存并附带独立请求标识。 */
    private ResponseEntity<?> error(int status, String code, String message, HttpServletRequest request) {
        String requestId = ObservationRequestAudit.requestId(request);
        boolean recorded = ensureAudit(status, request);
        return ResponseEntity.status(status).header("Cache-Control", "no-store")
            .header("X-Content-Type-Options", "nosniff").header("X-Request-Id", requestId)
            .header("X-Observation-Audit", recorded ? "recorded" : "unavailable")
            .body(Map.of("code", code, "message", message, "requestId", requestId, "at", Instant.now().toString()));
    }

    /** 补记绑定校验或排队阶段的失败；已有请求审计由唯一编号去重，资源故障明确告警。 */
    private boolean ensureAudit(int status, HttpServletRequest request) {
        if (auth == null || executor == null) {
            return false;
        }
        try {
            executor.execute(() -> {
                auth.auditRequest(null, request, ObservationRequestAudit.result(status));
                return true;
            });
            return true;
        } catch (RuntimeException exception) {
            registry.counter("app.observation.audit.failed").increment();
            log.warn("管理请求审计暂不可用，requestId={}", ObservationRequestAudit.requestId(request));
            return false;
        }
    }
}
