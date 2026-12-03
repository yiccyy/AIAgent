package com.aiagent.agent.observability.management;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.http.Cookie;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;

/** 使用隔离内存数据库验证真实会话、租户 SQL 和反馈事务，不依赖用户业务库。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class ObservationSecurityTests {
    private static final String PASSWORD = "test-only-Password-638214";
    @TempDir
    static Path directory;
    private JdbcTemplate jdbc;
    private ObservationAuthService auth;
    private ObservationTaskRepository tasks;
    private ObservationQualityRepository quality;
    private ObservationController controller;
    private ObservationQueryExecutor executor;
    private String passwordHash;

    @BeforeAll
    void initializeDatabaseAndServices() throws Exception {
        DriverManagerDataSource source = new DriverManagerDataSource("jdbc:h2:mem:observation-security-"
            + java.util.UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(source);
        createSchema();
        ObservationProperties properties = new ObservationProperties();
        Path key = directory.resolve("session-key");
        Files.writeString(key, ObservationCrypto.token());
        properties.setCursorKeyFile(key.toString());
        var manager = new DataSourceTransactionManager(source);
        auth = new ObservationAuthService(jdbc, properties, manager);
        ObservationCursor cursor = new ObservationCursor(properties);
        tasks = new ObservationTaskRepository(jdbc, cursor);
        quality = new ObservationQualityRepository(jdbc, manager, tasks, auth, cursor);
        executor = new ObservationQueryExecutor(properties, new SimpleMeterRegistry());
        controller = new ObservationController(auth, executor, tasks, mock(ObservationMetricRepository.class),
            quality, mock(ObservationHealthService.class), properties);
        passwordHash = ObservationCrypto.password(PASSWORD);
    }

    @BeforeEach
    void resetOnlyTestData() {
        for (String table : new String[] {"admin_session", "admin_audit", "admin_account", "model_call_observation",
            "task_feedback_audit", "task_feedback", "agent_task"}) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.update("INSERT INTO admin_account VALUES (1,'observer',?,'tenant-a','ACTIVE')", passwordHash);
        insertTask("task-a", "tenant-a");
        insertTask("task-b", "tenant-b");
    }

    @AfterAll
    void releaseQueryResources() {
        executor.close();
        jdbc.execute("SHUTDOWN");
    }

    @Test
    void loginPersistsOnlyTokenDigestsAndSetsProtectedProxyCookie() {
        ObservationController.LoginRequest body = new ObservationController.LoginRequest();
        body.setUsername("observer");
        body.setPassword(PASSWORD);
        ResponseEntity<?> response = controller.login(body, request());

        assertThat(response.getHeaders().getFirst(HttpHeaders.SET_COOKIE)).contains("obs_session=", "HttpOnly",
            "SameSite=Strict", "Path=/api/agent/management/observability");
        assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(((Map<?, ?>) response.getBody()).containsKey("cookieToken")).isFalse();
        assertThat(jdbc.queryForObject("SELECT LENGTH(token_hash) FROM admin_session", Integer.class)).isEqualTo(64);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit WHERE action='LOGIN'", Integer.class))
            .isEqualTo(1);
    }

    @Test
    void businessHeadersCannotGrantAdministratorIdentity() {
        MockHttpServletRequest request = request();
        request.addHeader("X-Tenant-Id", "tenant-a");
        request.addHeader("X-User-Id", "observer");
        request.addHeader("X-Role", "ADMIN");

        assertError(() -> controller.tasks(Map.of(), request), 401, "OBS_UNAUTHENTICATED");
    }

    @Test
    void crossOriginLoginAndMissingOriginAreRejectedBeforeSessionCreation() {
        MockHttpServletRequest foreign = new MockHttpServletRequest();
        foreign.addHeader("Origin", "https://untrusted.invalid");
        assertError(() -> auth.login("observer", PASSWORD, foreign), 403, "OBS_FORBIDDEN");
        assertError(() -> auth.login("observer", PASSWORD, new MockHttpServletRequest()), 403, "OBS_FORBIDDEN");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_session", Integer.class)).isZero();
    }

    @Test
    void sessionAndCsrfTokenAreBoundToEachOther() {
        Map<String, Object> first = auth.login("observer", PASSWORD, request());
        Map<String, Object> second = auth.login("observer", PASSWORD, request());
        MockHttpServletRequest request = authenticated(first);
        ObservationAdmin admin = auth.require(request);
        assertError(() -> auth.requireWrite(request, admin), 403, "OBS_FORBIDDEN");
        request.addHeader("X-Observation-CSRF", second.get("csrfToken"));
        assertError(() -> auth.requireWrite(request, admin), 403, "OBS_FORBIDDEN");
        request.removeHeader("X-Observation-CSRF");
        request.addHeader("X-Observation-CSRF", first.get("csrfToken"));
        assertThatCode(() -> auth.requireWrite(request, admin)).doesNotThrowAnyException();
    }

    @Test
    void feedbackControllerChecksCsrfBeforeChangingPersistentFeedback() {
        Map<String, Object> session = auth.login("observer", PASSWORD, request());
        MockHttpServletRequest request = authenticated(session);
        ObservationController.FeedbackRequest input = new ObservationController.FeedbackRequest();
        input.setLabel("UNSURE");
        input.setExpectedVersion(0);
        assertError(() -> controller.feedback("task-a", input, request), 403, "OBS_FORBIDDEN");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_feedback", Integer.class)).isZero();
        request.addHeader("X-Observation-CSRF", session.get("csrfToken"));
        request.removeHeader("Origin");
        request.addHeader("Origin", "https://untrusted.invalid");
        assertError(() -> controller.feedback("task-a", input, request), 403, "OBS_FORBIDDEN");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_feedback", Integer.class)).isZero();
        request.removeHeader("Origin");
        request.addHeader("Origin", "http://127.0.0.1:5173");
        ResponseEntity<?> response = controller.feedback("task-a", input, request);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(jdbc.queryForObject("SELECT label FROM task_feedback", String.class)).isEqualTo("UNSURE");
    }

    @Test
    void expiredRevokedAndDisabledSessionsLoseAccess() {
        MockHttpServletRequest request = authenticated(auth.login("observer", PASSWORD, request()));
        ObservationAdmin admin = auth.require(request);
        auth.logout(admin);
        assertError(() -> auth.require(request), 401, "OBS_UNAUTHENTICATED");
        MockHttpServletRequest expired = authenticated(auth.login("observer", PASSWORD, request()));
        jdbc.update("UPDATE admin_session SET expires_at=?", Timestamp.from(Instant.now().minusSeconds(1)));
        assertError(() -> auth.require(expired), 401, "OBS_UNAUTHENTICATED");
        MockHttpServletRequest disabled = authenticated(auth.login("observer", PASSWORD, request()));
        jdbc.update("UPDATE admin_account SET status='DISABLED'");
        assertError(() -> auth.require(disabled), 401, "OBS_UNAUTHENTICATED");
    }

    @Test
    void taskAndFeedbackQueriesHideCrossTenantObjectsLikeMissingObjects() {
        ObservationAdmin admin = auth.require(authenticated(auth.login("observer", PASSWORD, request())));
        assertThat(tasks.task(admin, "task-a")).containsEntry("id", "task-a");
        assertError(() -> tasks.task(admin, "task-b"), 404, "OBS_NOT_FOUND");
        assertError(() -> tasks.task(admin, "missing-task"), 404, "OBS_NOT_FOUND");
        assertError(() -> quality.feedback(admin, "task-b", "CONFIRMED_RESOLVED", 0), 404, "OBS_NOT_FOUND");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_feedback", Integer.class)).isZero();
    }

    @Test
    void feedbackUsesCompareAndSetAndAppendsOnlyCommittedHistory() {
        ObservationAdmin admin = auth.require(authenticated(auth.login("observer", PASSWORD, request())));
        assertThat(quality.current(admin, "task-a")).containsEntry("label", null).containsEntry("version", 0);
        quality.feedback(admin, "task-a", "CONFIRMED_RESOLVED", 0);
        assertError(() -> quality.feedback(admin, "task-a", "NOT_RESOLVED", 0), 409, "OBS_VERSION_CONFLICT");
        quality.feedback(admin, "task-a", "NOT_RESOLVED", 1);
        assertError(() -> quality.feedback(admin, "task-a", "UNSURE", 1), 409, "OBS_VERSION_CONFLICT");
        assertThat(quality.current(admin, "task-a")).containsEntry("label", "NOT_RESOLVED");
        assertThat(jdbc.queryForObject("SELECT version FROM task_feedback", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_feedback_audit", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit WHERE action='FEEDBACK'", Integer.class))
            .isEqualTo(2);
    }

    @Test
    void auditFailureRollsBackFeedbackAndHistoryTogether() {
        ObservationAdmin admin = auth.require(authenticated(auth.login("observer", PASSWORD, request())));
        jdbc.execute("ALTER TABLE admin_audit ADD CONSTRAINT reject_feedback CHECK (action<>'FEEDBACK')");
        try {
            assertThatThrownBy(() -> quality.feedback(admin, "task-a", "UNSURE", 0))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_feedback", Integer.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_feedback_audit", Integer.class)).isZero();
        } finally {
            jdbc.execute("ALTER TABLE admin_audit DROP CONSTRAINT reject_feedback");
        }
    }

    /** 仅建立测试所需结构，防止测试连接或迁移任何现有业务数据库。 */
    private void createSchema() {
        // H2 没有 MySQL 的 UTC_TIMESTAMP(精度)，只在本测试库绑定相同的绝对时间语义。
        jdbc.execute("CREATE ALIAS UTC_TIMESTAMP FOR \"com.aiagent.agent.observability.management."
            + "ObservationSecurityTests.currentTimestamp\"");
        jdbc.execute("CREATE TABLE admin_account(id BIGINT PRIMARY KEY,username VARCHAR(64),"
            + "password_hash VARCHAR(256),tenant_id VARCHAR(64),status VARCHAR(20))");
        jdbc.execute("CREATE TABLE admin_session(token_hash CHAR(64) PRIMARY KEY,account_id BIGINT,csrf_hash CHAR(64),"
            + "created_at TIMESTAMP,last_seen_at TIMESTAMP,expires_at TIMESTAMP,absolute_expires_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE admin_audit(id VARCHAR(36) PRIMARY KEY,account_id BIGINT,tenant_id VARCHAR(64),"
            + "action VARCHAR(40),target_hash CHAR(64),result VARCHAR(20),created_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE agent_task(id VARCHAR(64) PRIMARY KEY,tenant_id VARCHAR(64),status VARCHAR(20),"
            + "outcome VARCHAR(32),mode_snapshot VARCHAR(20),current_stage VARCHAR(32),"
            + "model_request_count INT DEFAULT 0,system_prompt_hash CHAR(64),"
            + "error_code VARCHAR(64),started_at TIMESTAMP,completed_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE model_call_observation(tenant_id VARCHAR(64),"
            + "task_id VARCHAR(64),purpose VARCHAR(32),mode_snapshot VARCHAR(20),model_version VARCHAR(128),"
            + "prompt_hash CHAR(64),config_hash CHAR(64))");
        jdbc.execute("CREATE VIEW observation_model_view AS SELECT * FROM model_call_observation");
        jdbc.execute("CREATE TABLE task_feedback(id BIGINT AUTO_INCREMENT PRIMARY KEY,tenant_id VARCHAR(64),"
            + "task_id VARCHAR(64),label VARCHAR(32),version INT,created_at TIMESTAMP,updated_at TIMESTAMP,"
            + "UNIQUE(tenant_id,task_id))");
        jdbc.execute("CREATE TABLE task_feedback_audit(id BIGINT AUTO_INCREMENT PRIMARY KEY,tenant_id VARCHAR(64),"
            + "task_id VARCHAR(64),actor VARCHAR(64),old_label VARCHAR(32),new_label VARCHAR(32),version INT,"
            + "created_at TIMESTAMP)");
    }

    /** H2 兼容函数以绝对时间提供当前时刻，不写死地区时区。 */
    public static Timestamp currentTimestamp(int precision) {
        return Timestamp.from(Instant.now());
    }

    private void insertTask(String id, String tenant) {
        jdbc.update("INSERT INTO agent_task(id,tenant_id,status,mode_snapshot,started_at) VALUES(?,?,'RUNNING',"
            + "'PROBLEM',?)", id, tenant, Timestamp.from(Instant.now()));
    }

    private MockHttpServletRequest request() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Origin", "http://127.0.0.1:5173");
        return request;
    }

    private MockHttpServletRequest authenticated(Map<String, Object> session) {
        MockHttpServletRequest request = request();
        request.setCookies(new Cookie(ObservationAuthService.COOKIE, session.get("cookieToken").toString()));
        return request;
    }

    /** 对越权、鉴权和冲突使用明确的有限错误协议。 */
    private void assertError(Runnable action, int status, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ObservationException.class, exception -> {
            assertThat(exception.getStatus()).isEqualTo(status);
            assertThat(exception.getCode()).isEqualTo(code);
        });
    }
}
