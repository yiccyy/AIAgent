package com.aiagent.agent.task.service;

import com.aiagent.agent.task.api.CreateTaskRequest;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 计算任务提交参数指纹，保证同一幂等键只能代表同一次用户意图。 */
final class TaskRequestHash {

    private TaskRequestHash() {
    }

    /** 依固定字段顺序和长度编码参数，避免分隔符碰撞造成不同请求同指纹。 */
    static String calculate(CreateTaskRequest request) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            addField(digest, request.content().trim());
            addField(digest, request.previousAssistantMessageId());
            addField(digest, request.queryTimezone());
            addField(digest, request.queryStartAt());
            addField(digest, request.queryEndAt());
            addField(digest, request.problemAction());
            addField(digest, request.currentProblemId());
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("当前 Java 环境不支持 SHA-256", exception);
        }
    }

    /** 用长度前缀区分空值、空字符串和包含分隔符的用户输入。 */
    private static void addField(MessageDigest digest, Object value) {
        if (value == null) {
            digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(-1).array());
            return;
        }
        byte[] bytes = value.toString().getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        digest.update(bytes);
    }
}
