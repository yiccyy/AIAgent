package com.aiagent.sandbox.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.aiagent.sandbox.config.properties.AppProperties.ApiSecurityProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** 验证只有持有内部令牌的调用方能够进入沙箱执行接口。 */
class SandboxApiSecurityFilterTests {

    private SandboxApiSecurityFilter filter;

    @BeforeEach
    void setUp() {
        ApiSecurityProperties properties = new ApiSecurityProperties();
        properties.setAuthToken("test-token");
        filter = new SandboxApiSecurityFilter(properties);
    }

    @Test
    void shouldAllowCorrectBearerToken() throws Exception {
        MockHttpServletRequest request = request();
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer test-token");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void shouldRejectMissingToken() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request(), response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(401);
    }

    private MockHttpServletRequest request() {
        return new MockHttpServletRequest("POST", "/internal/v1/sandbox-executions");
    }
}
