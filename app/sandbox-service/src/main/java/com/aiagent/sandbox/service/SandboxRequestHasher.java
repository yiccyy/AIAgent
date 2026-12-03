package com.aiagent.sandbox.service;

import com.aiagent.sandbox.api.SandboxExecutionRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.stereotype.Component;

/** 计算稳定请求摘要，用于识别同一幂等键下参数是否发生变化。 */
@Component
public class SandboxRequestHasher {

    /** 摘要只覆盖影响执行语义的字段，租户和幂等键由数据库唯一约束负责。 */
    public String calculate(SandboxExecutionRequest request) {
        String content = request.getLanguage().name() + "\0" + request.getTimeoutSeconds()
            + "\0" + request.getSourceCode();
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("运行环境不支持 SHA-256", exception);
        }
    }
}
