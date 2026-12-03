package com.aiagent.observability;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.web.filter.OncePerRequestFilter;

/** 各微服务共用的原始指标保护，避免复制认证代码或只依赖回环网络隔离。 */
@AutoConfiguration
@ConditionalOnProperty(name = "app.observability-metrics.enabled", havingValue = "true")
public class MetricsAccessConfiguration {
    /** 直方图在实例之间合并桶，禁止用各实例 P95 再求平均。 */
    @Bean
    public io.micrometer.core.instrument.config.MeterFilter runtimeHistogram() {
        return new io.micrometer.core.instrument.config.MeterFilter() {
            @Override
            public io.micrometer.core.instrument.distribution.DistributionStatisticConfig configure(
                io.micrometer.core.instrument.Meter.Id id,
                io.micrometer.core.instrument.distribution.DistributionStatisticConfig config) {
                if (id.getName().startsWith("app.tool.execution.")
                    || id.getName().startsWith("app.observation.") || id.getName().startsWith("agent.database.")) {
                    return io.micrometer.core.instrument.distribution.DistributionStatisticConfig.builder()
                        .percentilesHistogram(true).build().merge(config);
                }
                return config;
            }
        };
    }

    /** 所有启用采集的服务都使用同一认证边界，凭据文件只在启动时读取。 */
    @Bean
    public FilterRegistrationBean<OncePerRequestFilter> metricsAccess(Environment environment) throws IOException {
        String file = environment.getRequiredProperty("app.observability-metrics.password-file");
        String username = environment.getProperty("app.observability-metrics.username", "metrics");
        String password = Files.readString(Path.of(file)).strip();
        if (password.length() < 24) {
            throw new IllegalArgumentException("指标采集密码必须使用至少二十四字符随机值");
        }
        byte[] credential = (username + ":" + password).getBytes(StandardCharsets.UTF_8);
        OncePerRequestFilter filter = new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                FilterChain chain) throws ServletException, IOException {
                if (!authorized(request.getHeader("Authorization"), credential)) {
                    response.setHeader("WWW-Authenticate", "Basic realm=\"metrics\"");
                    response.setHeader("Cache-Control", "no-store");
                    response.setStatus(401);
                    return;
                }
                chain.doFilter(request, response);
            }
        };
        FilterRegistrationBean<OncePerRequestFilter> registration = new FilterRegistrationBean<>(filter);
        registration.addUrlPatterns("/actuator/prometheus");
        registration.setOrder(-100);
        return registration;
    }

    /** 常量时间比较凭据；非法和超长头直接拒绝，不记录认证正文。 */
    private static boolean authorized(String header, byte[] expected) {
        if (header == null || !header.startsWith("Basic ") || header.length() > 1024) {
            return false;
        }
        try {
            byte[] supplied = Base64.getDecoder().decode(header.substring(6));
            return MessageDigest.isEqual(expected, supplied);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }
}
