package com.aiagent.agent.observability.management;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 离线导入只接收有限元数据；未知字段直接拒绝，避免意外持久化原始回答或工具正文。 */
public final class ObservationImportFile {
    private final JsonNode root;
    private final String hash;

    /** 1、核验原文件摘要；2、解析对象；3、核对明确租户；4、后续按类型校验有限字段。 */
    public ObservationImportFile(byte[] content, String expectedHash, String tenant) {
        if (content.length == 0 || content.length > 16 * 1024 * 1024 || !expectedHash.matches("[a-fA-F0-9]{64}")) {
            throw new IllegalArgumentException("导入文件大小或 SHA-256 格式不合法");
        }
        try {
            hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
            if (!MessageDigest.isEqual(hash.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                expectedHash.toLowerCase(java.util.Locale.ROOT).getBytes(java.nio.charset.StandardCharsets.US_ASCII))) {
                throw new IllegalArgumentException("导入文件 SHA-256 不匹配");
            }
            root = new ObjectMapper().readTree(content);
            if (!root.isObject() || !tenant.equals(text(root, "tenantId", 64))) {
                throw new IllegalArgumentException("导入文件租户与显式授权范围不一致");
            }
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("运行环境缺少 SHA-256", exception);
        }
    }

    /** 读取已经核验摘要与租户的导入对象。 */
    public JsonNode getRoot() { return root; }
    /** 返回原始文件摘要，作为幂等来源键。 */
    public String getHash() { return hash; }

    /** 仅允许列出的键，不能通过附加 JSON 字段夹带敏感正文。 */
    public static void fields(JsonNode node, String... allowed) {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("导入条目必须是对象");
        }
        Set<String> names = Set.of(allowed);
        for (String name : node.propertyNames()) {
            if (!names.contains(name)) {
                throw new IllegalArgumentException("导入文件包含未允许的字段");
            }
        }
    }

    /** 标识符使用有限字符集，不接收自然语言、控制字符和任意嵌套对象。 */
    public static String text(JsonNode node, String key, int maximum) {
        JsonNode value = node.get(key);
        if (value == null || !value.isString()) {
            throw new IllegalArgumentException("导入缺少有效标识字段：" + key);
        }
        String result = value.asString();
        if (result.isBlank() || result.length() > maximum || !result.matches("[A-Za-z0-9._:/@+\\-]+")) {
            throw new IllegalArgumentException("导入标识字段不合法：" + key);
        }
        return result;
    }

    /** 空字段保留未知，有值时执行同样的标识符校验。 */
    public static String optionalText(JsonNode node, String key, int maximum) {
        return node.get(key) == null || node.get(key).isNull() ? null : text(node, key, maximum);
    }

    /** 价格精度与数据库列一致，禁止负价格及超范围值被数据库静默截断。 */
    public static BigDecimal amount(JsonNode node, String key) {
        JsonNode value = node.get(key);
        if (value == null || !value.isNumber()) {
            throw new IllegalArgumentException("价格必须为数字：" + key);
        }
        BigDecimal result = value.decimalValue();
        if (result.signum() < 0 || result.scale() > 10 || result.precision() - result.scale() > 10) {
            throw new IllegalArgumentException("价格数值或精度不合法：" + key);
        }
        return result;
    }

    /** 价格时间必须为明确UTC时刻，不能隐式使用本地业务时区。 */
    public static Instant time(JsonNode node, String key, boolean optional) {
        String text = optional ? optionalText(node, key, 40) : text(node, key, 40);
        if (text == null) {
            return null;
        }
        if (!text.endsWith("Z")) {
            throw new IllegalArgumentException("导入时间必须为 UTC 绝对时间");
        }
        return Instant.parse(text);
    }

    /** 一批评测限制一万条，先在内存完成全部格式校验，避免事务写到中途才发现重复样本。 */
    public static void samples(JsonNode rows) {
        if (rows == null || !rows.isArray() || rows.isEmpty() || rows.size() > 10000) {
            throw new IllegalArgumentException("评测必须包含一至一万条样本");
        }
        Set<String> ids = new HashSet<>();
        for (JsonNode sample : rows) {
            fields(sample, "sampleId", "taskId", "passed", "method");
            if (!ids.add(text(sample, "sampleId", 128))) {
                throw new IllegalArgumentException("同一运行包含重复样本标识");
            }
            optionalText(sample, "taskId", 64);
            String method = text(sample, "method", 32);
            if (!Set.of("RULE", "HUMAN", "MODEL_JUDGE").contains(method)
                || sample.get("passed") == null || !sample.get("passed").isBoolean()) {
                throw new IllegalArgumentException("评测方法或通过标记不合法");
            }
        }
    }
}
