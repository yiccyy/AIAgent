package com.aiagent.agent.observability.management;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 1、密码验证；2、持久会话；3、租户绑定；4、写请求同源和令牌验证。 */
@Service
@ConditionalOnProperty(name = "app.observability.enabled", havingValue = "true")
public class ObservationAuthService {
    public static final String COOKIE = "obs_session";
    public static final String COOKIE_PATH = "/api/agent/management/observability";
    private final JdbcTemplate jdbc;
    private final ObservationProperties properties;
    private final TransactionTemplate transactions;
    private final byte[] csrfKey;
    private final String dummyPassword = ObservationCrypto.password(ObservationCrypto.token());
    private final Cache<String, AtomicInteger> failures = Caffeine.newBuilder().maximumSize(1000)
        .expireAfterWrite(Duration.ofMinutes(15)).build();

    /** 装配本组件需要的可信配置与数据访问依赖。 */
    public ObservationAuthService(JdbcTemplate jdbc, ObservationProperties properties,
        org.springframework.transaction.PlatformTransactionManager manager) throws java.io.IOException {
        this.jdbc = jdbc;
        this.properties = properties;
        this.transactions = new TransactionTemplate(manager);
        csrfKey = java.nio.file.Files.readAllBytes(java.nio.file.Path.of(properties.getCursorKeyFile()));
        if (csrfKey.length < 32) {
            throw new IllegalArgumentException("管理会话密钥长度不足");
        }
    }

    /** 登录失败限速，不暴露账号存在性；成功会话和审计在同一事务内写入。 */
    public Map<String, Object> login(String username, String password, HttpServletRequest request) {
        sameOrigin(request);
        if (username == null || password == null || username.length() > 64 || password.length() > 256) {
            throw ObservationException.invalid("账号或密码格式不正确");
        }
        AtomicInteger attempts = failures.get(ObservationCrypto.hash(username), key -> new AtomicInteger());
        if (attempts.get() >= 8) {
            throw new ObservationException(429, "OBS_TOO_MANY_REQUESTS", "登录尝试过多，请稍后重试");
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT id,username,tenant_id,password_hash FROM admin_account WHERE username=? AND status='ACTIVE'",
            username);
        String encoded = rows.isEmpty() ? dummyPassword : (String) rows.get(0).get("password_hash");
        if (!ObservationCrypto.matches(password, encoded) || rows.isEmpty()) {
            attempts.incrementAndGet();
            audit(null, "LOGIN", username, "DENIED");
            throw new ObservationException(401, "OBS_UNAUTHENTICATED", "账号或密码不正确");
        }
        failures.invalidate(ObservationCrypto.hash(username));
        return transactions.execute(status -> createSession(rows.get(0)));
    }

    /** 用随机令牌建立服务端会话，返回的原令牌只交给控制器写 HttpOnly Cookie。 */
    private Map<String, Object> createSession(Map<String, Object> account) {
        String token = ObservationCrypto.token();
        String csrf = csrf(token);
        Instant now = Instant.now();
        Instant expiry = now.plus(properties.getSessionIdle());
        Instant absolute = now.plus(properties.getSessionLifetime());
        jdbc.update("INSERT INTO admin_session VALUES (?,?,?,?,?,?,?)", ObservationCrypto.hash(token),
            account.get("id"), ObservationCrypto.hash(csrf), Timestamp.from(now), Timestamp.from(now),
            Timestamp.from(expiry.isBefore(absolute) ? expiry : absolute), Timestamp.from(absolute));
        ObservationAdmin admin = new ObservationAdmin(((Number) account.get("id")).longValue(),
            account.get("username").toString(), account.get("tenant_id").toString(), ObservationCrypto.hash(token));
        audit(admin, "LOGIN", "session", "SUCCEEDED");
        Map<String, Object> result = new java.util.LinkedHashMap<>(session(admin, csrf, expiry));
        result.put("cookieToken", token);
        return result;
    }

    /** 从数据库恢复可信身份，普通用户头不参与任何管理授权。 */
    public ObservationAdmin require(HttpServletRequest request) {
        String hash = ObservationCrypto.hash(cookie(request));
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT a.id,a.username,a.tenant_id FROM admin_session s "
            + "JOIN admin_account a ON a.id=s.account_id WHERE s.token_hash=? AND s.expires_at>UTC_TIMESTAMP(6) "
            + "AND s.absolute_expires_at>UTC_TIMESTAMP(6) AND a.status='ACTIVE'", hash);
        if (rows.isEmpty()) {
            throw new ObservationException(401, "OBS_UNAUTHENTICATED", "请登录观测管理端");
        }
        Map<String, Object> row = rows.get(0);
        jdbc.update("UPDATE admin_session SET last_seen_at=UTC_TIMESTAMP(6), "
            + "expires_at=LEAST(absolute_expires_at,?) WHERE token_hash=?",
            Timestamp.from(Instant.now().plus(properties.getSessionIdle())), hash);
        return new ObservationAdmin(((Number) row.get("id")).longValue(), row.get("username").toString(),
            row.get("tenant_id").toString(), hash);
    }

    /** 写操作同时验证同源请求和会话绑定令牌，拒绝跨站登录及反馈。 */
    public void requireWrite(HttpServletRequest request, ObservationAdmin admin) {
        sameOrigin(request);
        String supplied = request.getHeader("X-Observation-CSRF");
        String expected = csrf(cookie(request));
        if (supplied == null || !MessageDigest.isEqual(supplied.getBytes(StandardCharsets.UTF_8),
            expected.getBytes(StandardCharsets.UTF_8))) {
            audit(admin, "CSRF", "request", "DENIED");
            throw new ObservationException(403, "OBS_FORBIDDEN", "请求校验失败，请刷新后重试");
        }
    }

    /** 返回会话展示信息，防跨站令牌可重复恢复，不因多标签页访问互相失效。 */
    public Map<String, Object> current(HttpServletRequest request, ObservationAdmin admin) {
        Timestamp expires = jdbc.queryForObject("SELECT expires_at FROM admin_session WHERE token_hash=?",
            Timestamp.class, admin.getTokenHash());
        return session(admin, csrf(cookie(request)), expires.toInstant());
    }

    /** 撤销服务端会话，旧 Cookie 随后不能再次获得权限。 */
    public void logout(ObservationAdmin admin) {
        transactions.executeWithoutResult(status -> {
            audit(admin, "LOGOUT", "session", "SUCCEEDED");
            jdbc.update("DELETE FROM admin_session WHERE token_hash=?", admin.getTokenHash());
        });
    }

    /** 审计写入失败向上传递，不能悄悄放行敏感读取或反馈写入。 */
    public void audit(ObservationAdmin admin, String action, String target, String result) {
        jdbc.update("INSERT INTO admin_audit VALUES (?,?,?,?,?,?,?)", UUID.randomUUID().toString(),
            admin == null ? null : admin.getId(), admin == null ? null : admin.getTenantId(), action,
            ObservationCrypto.hash(target), result, Timestamp.from(Instant.now()));
    }

    /** 响应请求编号就是该行审计编号，异常补记不覆盖最先确定的请求结果。 */
    public void auditRequest(ObservationAdmin admin, HttpServletRequest request, String result) {
        jdbc.update("INSERT INTO admin_audit(id,account_id,tenant_id,action,target_hash,result,created_at) "
            + "VALUES(?,?,?,'HTTP_REQUEST',?,?,?) ON DUPLICATE KEY UPDATE id=id",
            ObservationRequestAudit.requestId(request), admin == null ? null : admin.getId(),
            admin == null ? null : admin.getTenantId(), ObservationRequestAudit.target(request), result,
            Timestamp.from(Instant.now()));
    }

    /** 不信任跨源身份头，仅允许明确配置的本地管理来源。 */
    private void sameOrigin(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        if (origin == null || !properties.getAllowedOrigins().contains(origin)) {
            throw new ObservationException(403, "OBS_FORBIDDEN", "管理写请求必须来自受信任页面");
        }
    }

    /** 只从固定管理Cookie读取会话令牌，不接受业务身份头替代。 */
    private String cookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        return cookies == null ? "" : Arrays.stream(cookies).filter(item -> COOKIE.equals(item.getName()))
            .map(Cookie::getValue).findFirst().orElse("");
    }

    /** HMAC 从秘密会话派生 CSRF，数据库不保存可直接使用的原始令牌。 */
    private String csrf(String token) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(csrfKey, "HmacSHA256"));
            return java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(mac.doFinal(token.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException exception) {
            throw new IllegalStateException("会话验证失败", exception);
        }
    }

    /** 返回管理显示所需字段，原始会话只供响应层设置Cookie。 */
    private Map<String, Object> session(ObservationAdmin admin, String csrf, Instant expiry) {
        return Map.of("account", Map.of("username", admin.getUsername(), "tenantScope", admin.getTenantId()),
            "csrfToken", csrf, "expiresAt", expiry.toString());
    }
}
