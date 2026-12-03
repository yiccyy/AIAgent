package com.aiagent.mcp.client;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 验证 MCP 同步身份作用域、下游传递与幂等归属。 */
class McpUserContextTests {

    /** 请求身份必须覆盖共享认证信息，关闭后不得泄漏到后续用户。 */
    @Test
    void shouldForwardUserAndClearScope() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.COOKIE, "shared-account");
        headers.set("x-authorization-token", "model-token");
        try (var ignored = McpUserContext.open(identity("alice"))) {
            McpUserContext.applyHeaders(headers);
            assertThat(headers.getFirst("X-User-Id")).isEqualTo("alice");
            assertThat(headers.getFirst("X-Tenant-Id")).isEqualTo("tenant");
            assertThat(headers.containsHeader(HttpHeaders.COOKIE)).isFalse();
            assertThat(headers.containsHeader("x-authorization-token")).isFalse();
        }
        HttpHeaders next = new HttpHeaders();
        McpUserContext.applyHeaders(next);
        assertThat(next.containsHeader("X-User-Id")).isFalse();
    }

    /** 嵌套和其他线程的调用不应覆盖当前用户。 */
    @Test
    void shouldIsolateConcurrentAndNestedUsers() {
        try (var ignored = McpUserContext.open(identity("alice"))) {
            String other = CompletableFuture.supplyAsync(() -> {
                try (var scope = McpUserContext.open(identity("bob"))) {
                    return currentUser();
                }
            }).join();
            assertThat(other).isEqualTo("bob");
            try (var nested = McpUserContext.open(identity("charlie"))) {
                assertThat(currentUser()).isEqualTo("charlie");
            }
            assertThat(currentUser()).isEqualTo("alice");
        }
    }

    /** 同一业务参数在不同用户下应产生不同幂等摘要输入。 */
    @Test
    void shouldBindIdempotencyToUser() {
        Map<String, Object> first;
        try (var ignored = McpUserContext.open(identity("alice"))) {
            first = McpUserContext.scopedArguments(Map.of("app_id", "order"));
        }
        try (var ignored = McpUserContext.open(identity("bob"))) {
            assertThat(McpUserContext.scopedArguments(Map.of("app_id", "order"))).isNotEqualTo(first);
        }
        assertThatThrownBy(() -> McpUserContext.open(Map.of()))
            .isInstanceOf(IllegalArgumentException.class);
    }

    /** 模拟可信 Agent 提供的元数据，不通过工具参数传递身份。 */
    private Map<String, Object> identity(String user) {
        return Map.of("tenantId", "tenant", "userId", user);
    }

    /** 用真实下游请求头映射读取当前作用域，避免测试内部实现字段。 */
    private String currentUser() {
        HttpHeaders headers = new HttpHeaders();
        McpUserContext.applyHeaders(headers);
        return headers.getFirst("X-User-Id");
    }
}
