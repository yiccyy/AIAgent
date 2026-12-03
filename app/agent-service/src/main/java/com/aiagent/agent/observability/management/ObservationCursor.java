package com.aiagent.agent.observability.management;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 加密并认证游标，绑定租户、筛选、资源和水位，不能任意修改排序键。 */
@Component
@ConditionalOnProperty(name = "app.observability.enabled", havingValue = "true")
public class ObservationCursor {
    private final SecretKeySpec key;

    /** 装配游标加密所需的启动密钥。 */
    public ObservationCursor(ObservationProperties properties) throws Exception {
        byte[] secret = Files.readAllBytes(Path.of(properties.getCursorKeyFile()));
        key = new SecretKeySpec(MessageDigest.getInstance("SHA-256").digest(secret), "AES");
    }

    /** 返回包含最后排序键及首次查询水位的短时游标。 */
    public String encode(String fingerprint, String lastTime, String lastId, String snapshot) {
        String payload = fingerprint + "|" + Instant.now().plusSeconds(900) + "|" + lastTime + "|"
            + lastId + "|" + snapshot;
        try {
            byte[] nonce = new byte[12];
            new SecureRandom().nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
            byte[] encrypted = cipher.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            byte[] result = java.nio.ByteBuffer.allocate(nonce.length + encrypted.length)
                .put(nonce).put(encrypted).array();
            return Base64.getUrlEncoder().withoutPadding().encodeToString(result);
        } catch (java.security.GeneralSecurityException exception) {
            throw new IllegalStateException("游标生成失败", exception);
        }
    }

    /** 1、认证密文；2、校验筛选；3、检查有效期；4、返回已验证排序键。 */
    public String[] decode(String token, String fingerprint) {
        try {
            if (token.length() > 2048) {
                throw ObservationException.invalid("游标无效");
            }
            byte[] value = Base64.getUrlDecoder().decode(token);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, value, 0, 12));
            String[] parts = new String(cipher.doFinal(value, 12, value.length - 12), StandardCharsets.UTF_8)
                .split("\\|", -1);
            if (parts.length != 5 || !parts[0].equals(fingerprint)) {
                throw ObservationException.invalid("筛选条件已变化，请从第一页重新查询");
            }
            if (Instant.parse(parts[1]).isBefore(Instant.now())) {
                throw new ObservationException(400, "OBS_CURSOR_EXPIRED", "游标已过期，请刷新列表");
            }
            return parts;
        } catch (ObservationException exception) {
            throw exception;
        } catch (Exception exception) {
            throw ObservationException.invalid("游标无效，请刷新列表");
        }
    }
}
