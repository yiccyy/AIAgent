package com.aiagent.sandbox.web;

import com.aiagent.sandbox.config.properties.AppProperties.ApiSecurityProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** 对沙箱内部执行接口执行固定时间令牌校验，健康检查不经过该过滤器。 */
@Component
public class SandboxApiSecurityFilter extends OncePerRequestFilter {

    private static final String API_PREFIX = "/internal/v1/sandbox-executions";

    private final byte[] expectedAuthorization;

    public SandboxApiSecurityFilter(ApiSecurityProperties properties) {
        this.expectedAuthorization = bearer(properties.getAuthToken());
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith(API_PREFIX);
    }

    /** 1、读取 Authorization；2、固定时间比较令牌；3、失败时在进入业务层前拒绝。 */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
        FilterChain filterChain) throws ServletException, IOException {
        byte[] actualAuthorization = bytes(request.getHeader(HttpHeaders.AUTHORIZATION));
        if (!MessageDigest.isEqual(expectedAuthorization, actualAuthorization)) {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        filterChain.doFilter(request, response);
    }

    private byte[] bearer(String token) {
        return bytes("Bearer " + token);
    }

    private byte[] bytes(String value) {
        return value == null ? new byte[0] : value.getBytes(StandardCharsets.UTF_8);
    }
}
