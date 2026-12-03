package com.aiagent.agent.observability.management;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 验证游标认证与资源绑定，不能修改排序键或跨租户复用分页状态。 */
class ObservationCursorTests {
    @TempDir
    Path directory;
    private ObservationCursor cursor;

    @BeforeEach
    void createIndependentKey() throws Exception {
        ObservationProperties properties = new ObservationProperties();
        Path key = directory.resolve("cursor-key");
        Files.writeString(key, ObservationCrypto.token());
        properties.setCursorKeyFile(key.toString());
        cursor = new ObservationCursor(properties);
    }

    @Test
    void randomizedCiphertextRestoresAuthenticatedSortingKeys() {
        String first = cursor.encode("筛选摘要", "2026-01-01T00:00:00Z", "task-1", "2026-01-02T00:00:00Z");
        String second = cursor.encode("筛选摘要", "2026-01-01T00:00:00Z", "task-1", "2026-01-02T00:00:00Z");

        assertThat(first).isNotEqualTo(second).doesNotContain("task-1");
        assertThat(cursor.decode(first, "筛选摘要"))
            .containsExactly("筛选摘要", cursor.decode(first, "筛选摘要")[1],
                "2026-01-01T00:00:00Z", "task-1", "2026-01-02T00:00:00Z");
    }

    @Test
    void changedCiphertextAndDifferentTenantAreRejected() {
        String token = cursor.encode("租户甲", "2026-01-01T00:00:00Z", "task-1", "2026-01-02T00:00:00Z");
        byte[] encrypted = Base64.getUrlDecoder().decode(token);
        encrypted[encrypted.length - 1] ^= 1;
        String tampered = Base64.getUrlEncoder().withoutPadding().encodeToString(encrypted);

        assertInvalid(() -> cursor.decode(tampered, "租户甲"));
        assertInvalid(() -> cursor.decode(token, "租户乙"));
        assertInvalid(() -> cursor.decode("!不是Base64!", "租户甲"));
        assertInvalid(() -> cursor.decode("a".repeat(2049), "租户甲"));
        assertInvalid(() -> cursor.decode("AA", "租户甲"));
    }

    @Test
    void filterFingerprintIncludesTenantResourceAndEveryFilter() {
        Map<String, String> input = Map.of("from", "2026-01-01T00:00:00Z", "to", "2026-01-02T00:00:00Z");
        ObservationRange range = new ObservationRange(input);
        String fingerprint = range.fingerprint("tenant-1", "tasks");

        assertThat(fingerprint).isNotEqualTo(range.fingerprint("tenant-2", "tasks"));
        assertThat(fingerprint).isNotEqualTo(range.fingerprint("tenant-1", "feedback"));
        java.util.HashMap<String, String> changed = new java.util.HashMap<>(input);
        changed.put("status", "RUNNING");
        assertThat(fingerprint).isNotEqualTo(new ObservationRange(changed).fingerprint("tenant-1", "tasks"));
    }

    @Test
    void authenticatedButExpiredCursorHasSpecificRefreshError() throws Exception {
        String token = cursor.encode("筛选摘要", "2026-01-01T00:00:00Z", "task-1", "2026-01-02T00:00:00Z");
        String expired = expireAuthenticatedToken(token);

        assertThatThrownBy(() -> cursor.decode(expired, "筛选摘要"))
            .isInstanceOfSatisfying(ObservationException.class, exception -> {
                assertThat(exception.getStatus()).isEqualTo(400);
                assertThat(exception.getCode()).isEqualTo("OBS_CURSOR_EXPIRED");
            });
    }

    /** 用测试密钥制作已认证的过期样本，不能用篡改密文代替过期路径验证。 */
    private String expireAuthenticatedToken(String token) throws Exception {
        byte[] secret = Files.readAllBytes(directory.resolve("cursor-key"));
        SecretKeySpec key = new SecretKeySpec(MessageDigest.getInstance("SHA-256").digest(secret), "AES");
        byte[] value = Base64.getUrlDecoder().decode(token);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, value, 0, 12));
        String[] fields = new String(cipher.doFinal(value, 12, value.length - 12), StandardCharsets.UTF_8)
            .split("\\|", -1);
        fields[1] = Instant.now().minusSeconds(1).toString();
        byte[] nonce = new byte[12];
        new java.security.SecureRandom().nextBytes(nonce);
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
        byte[] encrypted = cipher.doFinal(String.join("|", fields).getBytes(StandardCharsets.UTF_8));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
            java.nio.ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array());
    }

    /** 非法输入统一返回有限错误码，不能泄露底层密码学异常。 */
    private void assertInvalid(Runnable operation) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(ObservationException.class, exception -> {
            assertThat(exception.getStatus()).isEqualTo(400);
            assertThat(exception.getCode()).isEqualTo("OBS_INVALID_REQUEST");
        });
    }
}
