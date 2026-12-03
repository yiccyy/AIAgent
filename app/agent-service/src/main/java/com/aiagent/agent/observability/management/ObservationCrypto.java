package com.aiagent.agent.observability.management;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** 密码使用带盐慢哈希，会话只在数据库保存摘要。 */
public final class ObservationCrypto {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int ITERATIONS = 600000;

    private ObservationCrypto() { }

    /** 产生不可预测的会话或防跨站请求令牌。 */
    public static String token() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** 生成摘要用于持久化令牌和关联标识，不存储秘密正文。 */
    public static String hash(String value) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("运行环境缺少 SHA-256", exception);
        }
    }

    /** 密码方案编码参数，允许未来安全升级而不改变密码列结构。 */
    public static String password(String value) {
        String salt = token();
        return ITERATIONS + ":" + salt + ":" + derive(value, salt, ITERATIONS);
    }

    /** 固定时间比较密码派生值，错误密码不暴露具体原因。 */
    public static boolean matches(String value, String encoded) {
        if (encoded == null || encoded.length() > 256) {
            return false;
        }
        String[] parts = encoded.split(":", -1);
        if (parts.length != 3) {
            return false;
        }
        try {
            int iterations = Integer.parseInt(parts[0]);
            return iterations >= 100000 && iterations <= 2000000
                && MessageDigest.isEqual(derive(value, parts[1], iterations).getBytes(StandardCharsets.UTF_8),
                    parts[2].getBytes(StandardCharsets.UTF_8));
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    /** 使用 JDK 自带 PBKDF2，避免另行引入自制密码学算法。 */
    private static String derive(String value, String salt, int iterations) {
        PBEKeySpec spec = new PBEKeySpec(value.toCharArray(), salt.getBytes(StandardCharsets.UTF_8), iterations, 256);
        try {
            return Base64.getEncoder().encodeToString(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).getEncoded());
        } catch (java.security.GeneralSecurityException exception) {
            throw new IllegalStateException("密码派生失败", exception);
        } finally {
            spec.clearPassword();
        }
    }
}
