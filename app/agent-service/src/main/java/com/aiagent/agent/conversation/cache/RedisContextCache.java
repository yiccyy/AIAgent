package com.aiagent.agent.conversation.cache;

import com.aiagent.agent.config.properties.ConversationCacheProperties;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/** 两组上下文缓存共用容量和完整性保护，不改变数据库中的完整内容。 */
@Slf4j
@RequiredArgsConstructor
public class RedisContextCache {
    private static final DefaultRedisScript<List> READ = script("read", List.class);
    private static final DefaultRedisScript<Long> VERIFY = script("verify", Long.class);
    private static final DefaultRedisScript<List> PAGE = script("page", List.class);
    private static final DefaultRedisScript<Long> STAGE = script("stage", Long.class);
    private static final DefaultRedisScript<Long> PUBLISH = script("publish", Long.class);
    private static final DefaultRedisScript<Long> APPEND = script("append", Long.class);
    private static final DefaultRedisScript<Long> REJECT = script("reject", Long.class);
    private static final long STAGE_TTL_SECONDS = 60;
    private final StringRedisTemplate redis;
    private final ConversationCacheProperties limits;
    private final int maxItems;
    private final Duration retention;

    /** 1、读取有界元数据；2、按条数和字节分页；3、再次核对版本，禁止混读。 */
    public Optional<Snapshot> load(List<String> keys) {
        Map<String, String> header = readHeader(keys);
        if (header.isEmpty()) {
            return Optional.empty();
        }
        int count = Integer.parseInt(header.get("item_count"));
        String generation = header.get("generation");
        List<String> entries = new ArrayList<>();
        while (entries.size() < count) {
            List<?> page = redis.execute(PAGE, keys, generation, Integer.toString(entries.size()),
                Integer.toString(Math.min(count, entries.size() + limits.getBatchSize()) - 1),
                Integer.toString(limits.getBatchBytes()));
            if (page == null || page.size() <= 1 || !generation.equals(page.get(0).toString())) {
                return Optional.empty();
            }
            page.subList(1, page.size()).forEach(value -> entries.add(value.toString()));
        }
        if (!Long.valueOf(1).equals(redis.execute(VERIFY, keys, generation, Integer.toString(count)))) {
            return Optional.empty();
        }
        return Optional.of(new Snapshot(header, List.copyOf(entries)));
    }

    /** 序列化过程中就停止超限重建，防止为了拒绝缓存而在应用内复制全部历史。 */
    public <T> void replace(List<String> keys, Map<String, String> metadata, List<T> values,
        Function<T, String> encoder) {
        long size = headerBytes(metadata);
        List<String> entries = new ArrayList<>();
        if (values.size() <= maxItems && size <= limits.getMaxBytes()) {
            for (T value : values) {
                String entry = encoder.apply(value);
                int entryBytes = bytes(entry);
                size += entryBytes;
                if (size > limits.getMaxBytes() || entryBytes > limits.getMaxEntryBytes()) {
                    break;
                }
                entries.add(entry);
            }
        }
        if (entries.size() != values.size() || size > limits.getMaxBytes()) {
            reject(keys, metadata.get("version"), metadata.get("last_sequence"));
            log.warn("上下文缓存超过容量限制，保留数据库完整内容，条数={}，已检查字节数={}", values.size(), size);
            return;
        }
        replace(keys, metadata, entries);
    }

    /** 先拒绝过大内容，再分批暂存，最后原子发布；中断时临时键自动到期。 */
    public void replace(List<String> keys, Map<String, String> metadata, List<String> entries) {
        Map<String, String> header = new LinkedHashMap<>(metadata);
        long bytes = headerBytes(header) + entries.stream().mapToLong(RedisContextCache::bytes).sum();
        int maxEntry = entries.stream().mapToInt(RedisContextCache::bytes).max().orElse(0);
        if (entries.size() > maxItems || bytes > limits.getMaxBytes() || maxEntry > limits.getMaxEntryBytes()) {
            reject(keys, header.get("version"), header.get("last_sequence"));
            log.warn("上下文缓存超过容量限制，保留数据库完整内容，条数={}，字节数={}", entries.size(), bytes);
            return;
        }
        String generation = value(redis.opsForHash().get(keys.get(0), "generation"));
        String stagingKey = keys.get(1) + ":staging:" + UUID.randomUUID();
        completeHeader(header, entries.size(), bytes, maxEntry);
        try {
            upload(stagingKey, entries);
            publish(keys, stagingKey, generation, header);
        } finally {
            redis.unlink(stagingKey);
        }
    }

    /** 单条超限时仅发送失效信号，不把超大正文传入 Redis。 */
    public void append(List<String> keys, long sequence, String entry, boolean userMessage) {
        boolean oversized = bytes(entry) > limits.getMaxEntryBytes();
        Long result = redis.execute(APPEND, keys, Long.toString(sequence), oversized ? "" : entry,
            Long.toString(retention.toSeconds()), Integer.toString(maxItems), Integer.toString(limits.getMaxBytes()),
            UUID.randomUUID().toString(), userMessage ? "1" : "0", oversized ? "0" : "1");
        if (Long.valueOf(-1).equals(result)) {
            log.warn("上下文缓存达到容量限制或事件不连续，后续回源数据库，sequence={}", sequence);
        }
    }

    /** 清理采用异步释放内存，升级前遗留的大键也不在主线程逐项删除。 */
    public void invalidate(List<String> keys) {
        redis.unlink(keys);
    }

    /** 元数据只在新布局、容量和条数通过校验后返回。 */
    private Map<String, String> readHeader(List<String> keys) {
        List<?> result = redis.execute(READ, keys, Integer.toString(maxItems),
            Integer.toString(limits.getMaxBytes()), Integer.toString(limits.getMaxEntryBytes()));
        Map<String, String> header = new LinkedHashMap<>();
        if (result != null) {
            for (int index = 0; index < result.size(); index += 2) {
                header.put(result.get(index).toString(), result.get(index + 1).toString());
            }
        }
        return header;
    }

    /** 每批同时限制条数和字节数，不能只限制条数而放入多条大事件。 */
    private void upload(String stagingKey, List<String> entries) {
        List<String> batch = new ArrayList<>();
        int size = 0;
        for (String entry : entries) {
            int entryBytes = bytes(entry);
            if (!batch.isEmpty() && (batch.size() >= limits.getBatchSize()
                || size + entryBytes > limits.getBatchBytes())) {
                uploadBatch(stagingKey, batch);
                batch.clear();
                size = 0;
            }
            batch.add(entry);
            size += entryBytes;
        }
        if (!batch.isEmpty()) {
            uploadBatch(stagingKey, batch);
        }
    }

    /** 暂存键每批续期；即使网络超时无法确认结果，也有到期清理保障。 */
    private void uploadBatch(String stagingKey, List<String> batch) {
        List<String> args = new ArrayList<>();
        args.add(Long.toString(STAGE_TTL_SECONDS));
        args.addAll(batch);
        redis.execute(STAGE, List.of(stagingKey), args.toArray());
    }

    /** 比较暂存期间的更新标识及数据库版本，避免覆盖同时追加的事件或摘要。 */
    private void publish(List<String> keys, String stagingKey, String generation, Map<String, String> header) {
        List<String> args = new ArrayList<>(List.of(header.get("version"), header.get("last_sequence"),
            generation, header.get("item_count"), Long.toString(retention.toSeconds())));
        header.forEach((key, value) -> {
            args.add(key);
            args.add(value);
        });
        redis.execute(PUBLISH, List.of(keys.get(0), keys.get(1), stagingKey), args.toArray());
    }

    /** 超限留小型失效标记，保留位置和版本，阻止迟到重建恢复旧缓存。 */
    private void reject(List<String> keys, String version, String sequence) {
        redis.execute(REJECT, keys, version, sequence, Long.toString(retention.toSeconds()),
            UUID.randomUUID().toString());
    }

    /** 内部字段预留固定空间，内容计费使用 UTF-8 字节而不是字符数。 */
    private long headerBytes(Map<String, String> header) {
        return 1024L + header.entrySet().stream()
            .mapToLong(entry -> bytes(entry.getKey()) + bytes(entry.getValue())).sum();
    }

    /** 写入完整性字段，每次修改都更换随机版本，防止相同序号下读到不同内容。 */
    private void completeHeader(Map<String, String> header, int count, long bytes, int maxEntry) {
        header.put("cache_layout", "1");
        header.put("valid", "1");
        header.put("generation", UUID.randomUUID().toString());
        header.put("item_count", Integer.toString(count));
        header.put("payload_bytes", Long.toString(bytes));
        header.put("max_entry_bytes", Integer.toString(maxEntry));
    }

    /** 统一计算实际序列化内容大小，包括中文和 JSON 转义。 */
    public static int bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    /** 缺失版本使用空串，与 Lua 比较规则一致。 */
    private String value(Object value) {
        return value == null ? "" : value.toString();
    }

    /** 从资源加载脚本，避免在业务服务中混入多页 Lua。 */
    public static <T> DefaultRedisScript<T> script(String name, Class<T> resultType) {
        DefaultRedisScript<T> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("redis/context/" + name + ".lua"));
        script.setResultType(resultType);
        return script;
    }

    /** 一次完整读取的元数据和事件，两者通过同一更新标识校验。 */
    @Getter
    @RequiredArgsConstructor
    public static class Snapshot {
        private final Map<String, String> header;
        private final List<String> entries;
    }
}
