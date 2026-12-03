package com.aiagent.agent.observability.management;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** 请求审计按规范摘要区分筛选，不保存秘密或信任浏览器提供的关联编号。 */
class ObservationRequestAuditTests {
    @Test
    void queryOrderDoesNotChangeDigestButEffectiveFilterDoes() {
        MockHttpServletRequest first = request();
        first.addParameter("mode", "PROBLEM");
        first.addParameter("status", "RUNNING");
        MockHttpServletRequest second = request();
        second.addParameter("status", "RUNNING");
        second.addParameter("mode", "PROBLEM");
        assertThat(ObservationRequestAudit.target(first)).isEqualTo(ObservationRequestAudit.target(second));
        second.setParameter("status", "FAILED");
        assertThat(ObservationRequestAudit.target(first)).isNotEqualTo(ObservationRequestAudit.target(second));
    }

    @Test
    void passwordCookiesAndBodiesNeverEnterCanonicalTarget() {
        MockHttpServletRequest first = request();
        MockHttpServletRequest second = request();
        second.addParameter("password", "test-only-secret");
        second.addParameter("token", "test-only-token");
        second.addHeader("Cookie", "obs_session=test-only-session");
        second.addHeader("X-Observation-CSRF", "test-only-csrf");
        second.setContent("test-only-body".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(ObservationRequestAudit.target(second)).hasSize(64)
            .isEqualTo(ObservationRequestAudit.target(first)).doesNotContain("test-only");
    }

    @Test
    void requestIdIsGeneratedOnServerAndStableThroughHandling() {
        MockHttpServletRequest request = request();
        request.addHeader("X-Request-Id", "browser-controlled");
        String requestId = ObservationRequestAudit.requestId(request);
        assertThat(requestId).isNotEqualTo("browser-controlled")
            .isEqualTo(ObservationRequestAudit.requestId(request));
        assertThat(java.util.UUID.fromString(requestId)).isNotNull();
    }

    private MockHttpServletRequest request() {
        return new MockHttpServletRequest("GET", "/api/management/observability/tasks");
    }
}
