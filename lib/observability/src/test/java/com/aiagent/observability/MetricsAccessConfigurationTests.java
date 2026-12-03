package com.aiagent.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

/** 直接检查实际指标过滤器，回环访问也不能绕过身份验证。 */
class MetricsAccessConfigurationTests {
    private static final String PASSWORD = "test-only-metrics-secret-with-32-characters";
    @TempDir
    Path directory;
    private MockEnvironment environment;
    private OncePerRequestFilter filter;

    @BeforeEach
    void initializeProtectedMetrics() throws Exception {
        Path passwordFile = directory.resolve("metrics-password");
        Files.writeString(passwordFile, PASSWORD + "\n");
        environment = new MockEnvironment()
            .withProperty("app.observability-metrics.password-file", passwordFile.toString());
        var registration = new MetricsAccessConfiguration().metricsAccess(environment);
        assertThat(registration.getUrlPatterns()).containsExactly("/actuator/prometheus");
        filter = registration.getFilter();
    }

    @Test
    void validBasicAuthenticationReachesScrapeHandler() throws Exception {
        AtomicBoolean reached = new AtomicBoolean();
        MockHttpServletResponse response = invoke(basic("metrics", PASSWORD), reached);

        assertThat(reached.get()).isTrue();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void missingWrongMalformedAndOversizedCredentialsCannotReachHandler() throws Exception {
        for (String header : new String[] {null, basic("other", PASSWORD), basic("metrics", "wrong"),
            "Basic !!!", "Bearer token", "Basic " + "a".repeat(1025)}) {
            AtomicBoolean reached = new AtomicBoolean();
            MockHttpServletResponse response = invoke(header, reached);
            assertThat(reached.get()).isFalse();
            assertThat(response.getStatus()).isEqualTo(401);
            assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
            assertThat(response.getHeader("WWW-Authenticate")).isEqualTo("Basic realm=\"metrics\"");
            assertThat(response.getContentAsString()).doesNotContain(PASSWORD);
        }
    }

    @Test
    void shortCredentialPreventsStartingUnprotectedMetrics() throws Exception {
        Path file = directory.resolve("short-password");
        Files.writeString(file, "short");
        environment.withProperty("app.observability-metrics.password-file", file.toString());

        assertThatThrownBy(() -> new MetricsAccessConfiguration().metricsAccess(environment))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("二十四");
    }

    /** 使用新请求执行过滤器，避免复用 OncePerRequestFilter 的请求标记影响结果。 */
    private MockHttpServletResponse invoke(String header, AtomicBoolean reached) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/prometheus");
        if (header != null) {
            request.addHeader("Authorization", header);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (input, output) -> reached.set(true));
        return response;
    }

    private String basic(String username, String password) {
        return "Basic " + Base64.getEncoder().encodeToString(
            (username + ":" + password).getBytes(StandardCharsets.UTF_8));
    }
}
