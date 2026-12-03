package com.aiagent.agent.tool.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 根据同一次工具调用的稳定标识生成幂等键，供落库和每次 MCP 重试共同使用。 */
public final class ToolIdempotencyKeyGenerator {

    private ToolIdempotencyKeyGenerator() {
    }

    /** 使用任务和工具调用标识生成固定长度的键，避免原始标识超过下游字段长度。 */
    public static String generate(String taskId, String toolCallId) {
        if (taskId == null || taskId.isBlank() || toolCallId == null || toolCallId.isBlank()) {
            throw new IllegalArgumentException("任务和工具调用标识不能为空");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] content = (taskId + ":" + toolCallId).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(digest.digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("运行环境不支持 SHA-256", exception);
        }
    }
}
