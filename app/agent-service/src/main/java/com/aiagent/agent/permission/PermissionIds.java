package com.aiagent.agent.permission;

import com.aiagent.agent.common.user.UserRequestContext;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** 权限标识校验与 Redis 分区生成，禁止通配符和分隔符拼接造成跨用户碰撞。 */
public final class PermissionIds {

    private static final Pattern APP_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,159}");
    private static final Pattern USER_ID = Pattern.compile("[A-Za-z0-9._:@-]{1,64}");

    private PermissionIds() {
    }

    /** 服务权限针对精确标识，不接受空串、通配符或模型自行拼接的查询表达式。 */
    public static boolean validAppId(String appId) {
        return appId != null && APP_ID.matcher(appId).matches();
    }

    /** 即使内部调用绕过 HTTP 入口，也不能用空身份查询权限。 */
    public static boolean validUser(UserRequestContext user) {
        return user != null && validUserId(user.tenantId()) && validUserId(user.userId());
    }

    /** 长度前缀消除身份中冒号造成的歧义，同一用户的集合、临时集合和锁共享 Redis 槽。 */
    public static String cacheKey(UserRequestContext user) {
        if (!validUser(user)) {
            throw new IllegalArgumentException("缺少可信用户身份");
        }
        String source = user.tenantId().length() + ":" + user.tenantId() + user.userId();
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8));
            return "aiagent:permission:{" + HexFormat.of().formatHex(hash) + "}:service-query:v1";
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("运行环境不支持 SHA-256", exception);
        }
    }

    /** 与可信网关身份解析使用相同字符边界。 */
    private static boolean validUserId(String value) {
        return value != null && USER_ID.matcher(value).matches();
    }
}
