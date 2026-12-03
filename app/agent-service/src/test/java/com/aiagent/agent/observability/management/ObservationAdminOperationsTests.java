package com.aiagent.agent.observability.management;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.http.Cookie;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;

/** 使用独立 H2 验证运维事务、会话撤销和 HTTP 审计，不操作任何运行环境账号。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class ObservationAdminOperationsTests {
    private static final String PASSWORD = "test-old-password-638214";
    private static final String NEW_PASSWORD = "test-new-password-276391";
    @TempDir
    static Path directory;
    private DriverManagerDataSource source;
    private JdbcTemplate jdbc;
    private ObservationAuthService auth;
    private ObservationQueryExecutor executor;
    private ObservationProperties properties;
    private String originalHash;

    @BeforeAll
    void createIsolatedDatabaseAndServices() throws Exception {
        source = new DriverManagerDataSource("jdbc:h2:mem:admin-operations-" + UUID.randomUUID()
            + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(source);
        createSchema();
        properties = new ObservationProperties();
        Path key = directory.resolve("session-key");
        Files.writeString(key, ObservationCrypto.token());
        properties.setCursorKeyFile(key.toString());
        auth = new ObservationAuthService(jdbc, properties, new DataSourceTransactionManager(source));
        executor = new ObservationQueryExecutor(properties, new SimpleMeterRegistry());
        originalHash = ObservationCrypto.password(PASSWORD);
    }

    @BeforeEach
    void initializeOnlyTestAccount() {
        jdbc.update("DELETE FROM admin_session");
        jdbc.update("DELETE FROM admin_audit");
        jdbc.update("DELETE FROM admin_account");
        jdbc.update("INSERT INTO admin_account(id,username,password_hash,tenant_id,status,created_at) "
            + "VALUES(1,'observer',?,'tenant-1','ACTIVE',?)", originalHash, Timestamp.from(Instant.now()));
    }

    @AfterAll
    void closeIsolatedResources() {
        executor.close();
        jdbc.execute("SHUTDOWN");
    }

    @Test
    void rotateRevokesOldPasswordAndEveryExistingSession() throws Exception {
        MockHttpServletRequest old = authenticated(auth.login("observer", PASSWORD, request("POST", "/session")));
        String auditId = command("ROTATE", NEW_PASSWORD);
        assertError(() -> auth.require(old), 401);
        assertError(() -> auth.login("observer", PASSWORD, request("POST", "/session")), 401);
        assertThat(auth.login("observer", NEW_PASSWORD, request("POST", "/session"))).containsKey("cookieToken");
        assertThat(jdbc.queryForMap("SELECT action,result FROM admin_audit WHERE id=?", auditId))
            .containsEntry("action", "ADMIN_ROTATE").containsEntry("result", "SUCCEEDED");
    }

    @Test
    void revokeKeepsPasswordButDisableAlsoPreventsFutureLogin() throws Exception {
        MockHttpServletRequest old = authenticated(auth.login("observer", PASSWORD, request("POST", "/session")));
        command("REVOKE", null);
        assertError(() -> auth.require(old), 401);
        MockHttpServletRequest current = authenticated(auth.login("observer", PASSWORD, request("POST", "/session")));
        command("DISABLE", null);
        assertError(() -> auth.require(current), 401);
        assertError(() -> auth.login("observer", PASSWORD, request("POST", "/session")), 401);
        assertThatThrownBy(() -> command("ROTATE", NEW_PASSWORD)).hasMessageContaining("停用");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit WHERE action IN "
            + "('ADMIN_REVOKE','ADMIN_DISABLE')", Integer.class)).isEqualTo(2);
    }

    @Test
    void createRemainsIdempotentAndCannotChangeExistingScope() throws Exception {
        command("CREATE", NEW_PASSWORD);
        assertThat(jdbc.queryForObject("SELECT password_hash FROM admin_account", String.class))
            .isEqualTo(originalHash);
        assertThat(jdbc.queryForObject("SELECT result FROM admin_audit WHERE action='ADMIN_CREATE'", String.class))
            .isEqualTo("REUSED");
        try (Connection connection = source.getConnection()) {
            assertThatThrownBy(() -> ObservationAdminCommand.execute(
                connection, "REVOKE", "observer", "tenant-2", null))
                .hasMessageContaining("租户");
        }
        assertThat(jdbc.queryForObject("SELECT tenant_id FROM admin_account", String.class)).isEqualTo("tenant-1");
    }

    @Test
    void auditFailureRollsBackPasswordAndSessionRevocation() throws Exception {
        auth.login("observer", PASSWORD, request("POST", "/session"));
        jdbc.execute("ALTER TABLE admin_audit ADD CONSTRAINT reject_admin CHECK(action NOT LIKE 'ADMIN_%')");
        try {
            assertThatThrownBy(() -> command("ROTATE", NEW_PASSWORD)).isInstanceOf(java.sql.SQLException.class);
            assertThat(jdbc.queryForObject("SELECT password_hash FROM admin_account", String.class))
                .isEqualTo(originalHash);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_session", Integer.class)).isEqualTo(1);
        } finally {
            jdbc.execute("ALTER TABLE admin_audit DROP CONSTRAINT reject_admin");
        }
    }

    @Test
    void passwordFileRejectsPublicPermissionsSymlinksAndShortValues() throws Exception {
        Path file = directory.resolve("admin-password");
        Files.writeString(file, NEW_PASSWORD);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        assertThat(ObservationAdminCommand.readPassword(file)).isEqualTo(NEW_PASSWORD);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r-----"));
        assertThatThrownBy(() -> ObservationAdminCommand.readPassword(file)).hasMessageContaining("当前用户");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        Path link = directory.resolve("password-link");
        Files.createSymbolicLink(link, file);
        assertThatThrownBy(() -> ObservationAdminCommand.readPassword(link)).hasMessageContaining("非链接");
        Files.writeString(file, "short");
        assertThatThrownBy(() -> ObservationAdminCommand.readPassword(file)).hasMessageContaining("十六");
    }

    /** 本地短密码是明确环境例外，未声明环境或混合配置不能降低原有密码限制。 */
    @Test
    void shortPasswordIsAcceptedOnlyForSingleLocalProfile() {
        ObservationAdminCommand.validatePassword("local1", "observation-local");
        assertThatThrownBy(() -> ObservationAdminCommand.validatePassword("local", "observation-local"))
            .hasMessageContaining("六");
        for (String profiles : new String[] {null, "", "production", "prod,observation-local"}) {
            assertThatThrownBy(() -> ObservationAdminCommand.validatePassword("local1", profiles))
                .hasMessageContaining("十六");
        }
    }

    @Test
    void unauthenticatedAndForbiddenRequestsCanBeFoundByResponseRequestId() {
        ObservationController controller = controller(mock(ObservationMetricRepository.class),
            mock(ObservationQualityRepository.class));
        MockHttpServletRequest missing = request("GET", "/overview");
        missing.addHeader("X-Tenant-Id", "forged-tenant");
        assertError(() -> controller.overview(Map.of(), missing), 401);
        assertAudit(missing, "UNAUTHENTICATED");
        Map<String, Object> session = auth.login("observer", PASSWORD, request("POST", "/session"));
        MockHttpServletRequest forbidden = authenticated(session);
        assertThat(auth.require(forbidden).getTenantId()).isEqualTo("tenant-1");
        forbidden.setMethod("PUT");
        forbidden.setRequestURI("/api/management/observability/tasks/task-1/feedback");
        ObservationController.FeedbackRequest body = new ObservationController.FeedbackRequest();
        body.setLabel("UNSURE");
        assertError(() -> controller.feedback("task-1", body, forbidden), 403);
        assertAudit(forbidden, "FORBIDDEN");
    }

    @Test
    void versionConflictKeepsSameRequestIdThroughExceptionHandler() {
        ObservationQualityRepository quality = mock(ObservationQualityRepository.class);
        when(quality.feedback(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt()))
            .thenThrow(new ObservationException(409, "OBS_VERSION_CONFLICT", "反馈已变更"));
        ObservationController controller = controller(mock(ObservationMetricRepository.class), quality);
        Map<String, Object> session = auth.login("observer", PASSWORD, request("POST", "/session"));
        MockHttpServletRequest request = authenticated(session);
        assertThat(auth.require(request).getTenantId()).isEqualTo("tenant-1");
        request.setMethod("PUT");
        request.setRequestURI("/api/management/observability/tasks/task-1/feedback");
        request.addHeader("X-Observation-CSRF", session.get("csrfToken"));
        ObservationController.FeedbackRequest body = new ObservationController.FeedbackRequest();
        body.setLabel("UNSURE");
        assertError(() -> controller.feedback("task-1", body, request), 409);
        ObservationExceptionHandler handler = new ObservationExceptionHandler();
        handler.setAudit(auth, executor, new SimpleMeterRegistry());
        var response = handler.expected(new ObservationException(409, "OBS_VERSION_CONFLICT", "反馈已变更"), request);
        assertThat(((Map<?, ?>) response.getBody()).get("requestId"))
            .isEqualTo(ObservationRequestAudit.requestId(request));
        assertAudit(request, "VERSION_CONFLICT");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit WHERE id=?", Integer.class,
            ObservationRequestAudit.requestId(request))).isEqualTo(1);
    }

    @Test
    void aggregationCacheNeverSkipsAuthenticationAuditOrFeedbackInvalidation() {
        ObservationMetricRepository metrics = mock(ObservationMetricRepository.class);
        when(metrics.overview(any(), any())).thenReturn(Map.of("sampleCount", 1));
        ObservationQualityRepository quality = mock(ObservationQualityRepository.class);
        when(quality.feedback(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt()))
            .thenReturn(Map.of("version", 1));
        ObservationController controller = controller(metrics, quality);
        controller.setCache(new ObservationReadCache(properties));
        Map<String, Object> session = auth.login("observer", PASSWORD, request("POST", "/session"));
        Map<String, String> input = Map.of("from", "2026-11-14T00:00:00Z", "to", "2026-11-15T00:00:00Z");
        controller.overview(input, authenticated(session));
        controller.overview(input, authenticated(session));
        verify(metrics, times(1)).overview(any(), any());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit WHERE action='HTTP_REQUEST'", Integer.class))
            .isEqualTo(2);
        MockHttpServletRequest write = authenticated(session);
        write.setMethod("PUT");
        write.addHeader("X-Observation-CSRF", session.get("csrfToken"));
        ObservationController.FeedbackRequest body = new ObservationController.FeedbackRequest();
        body.setLabel("UNSURE");
        controller.feedback("task-1", body, write);
        controller.overview(input, authenticated(session));
        verify(metrics, times(2)).overview(any(), any());
        jdbc.update("UPDATE admin_account SET status='DISABLED'");
        assertError(() -> controller.overview(input, authenticated(session)), 401);
        verify(metrics, times(2)).overview(any(), any());
    }

    /** 测试只使用固定、无敏感正文的账号元数据。 */
    private String command(String action, String password) throws Exception {
        try (Connection connection = source.getConnection()) {
            return ObservationAdminCommand.execute(connection, action, "observer", "tenant-1", password);
        }
    }

    private ObservationController controller(ObservationMetricRepository metrics,
        ObservationQualityRepository quality) {
        return new ObservationController(auth, executor, mock(ObservationTaskRepository.class), metrics, quality,
            mock(ObservationHealthService.class), properties);
    }

    private MockHttpServletRequest request(String method, String suffix) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/api/management/observability" + suffix);
        request.addHeader("Origin", "http://127.0.0.1:5173");
        return request;
    }

    private MockHttpServletRequest authenticated(Map<String, Object> session) {
        MockHttpServletRequest request = request("GET", "/session");
        request.setCookies(new Cookie(ObservationAuthService.COOKIE, session.get("cookieToken").toString()));
        return request;
    }

    private void assertAudit(MockHttpServletRequest request, String expected) {
        Map<String, Object> audit = jdbc.queryForMap("SELECT result,target_hash FROM admin_audit WHERE id=?",
            ObservationRequestAudit.requestId(request));
        assertThat(audit).containsEntry("result", expected)
            .containsEntry("target_hash", ObservationRequestAudit.target(request));
    }

    private void assertError(Runnable operation, int status) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(ObservationException.class,
            exception -> assertThat(exception.getStatus()).isEqualTo(status));
    }

    /** 仅创建本测试使用的现有字段，不改变应用迁移文件或运行数据库。 */
    private void createSchema() {
        jdbc.execute("CREATE ALIAS UTC_TIMESTAMP FOR \"com.aiagent.agent.observability.management."
            + "ObservationAdminOperationsTests.currentTimestamp\"");
        jdbc.execute("CREATE TABLE admin_account(id BIGINT AUTO_INCREMENT PRIMARY KEY,username VARCHAR(64) UNIQUE,"
            + "password_hash VARCHAR(256),tenant_id VARCHAR(64),status VARCHAR(20),created_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE admin_session(token_hash CHAR(64) PRIMARY KEY,account_id BIGINT,csrf_hash CHAR(64),"
            + "created_at TIMESTAMP,last_seen_at TIMESTAMP,expires_at TIMESTAMP,absolute_expires_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE admin_audit(id VARCHAR(36) PRIMARY KEY,account_id BIGINT,tenant_id VARCHAR(64),"
            + "action VARCHAR(40),target_hash CHAR(64),result VARCHAR(20),created_at TIMESTAMP)");
    }

    public static Timestamp currentTimestamp(int precision) {
        return Timestamp.from(Instant.now());
    }
}
