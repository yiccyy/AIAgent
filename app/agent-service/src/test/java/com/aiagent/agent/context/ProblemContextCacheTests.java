package com.aiagent.agent.context;

import com.aiagent.agent.common.redis.AgentRedisKeys;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.properties.AppProperties.ConversationProperties;
import com.aiagent.agent.conversation.cache.ProblemContextData;
import com.aiagent.agent.conversation.entity.ConversationEventEntity;
import com.aiagent.agent.conversation.entity.ProblemContextEntity;
import com.aiagent.agent.conversation.service.ProblemContextCacheService;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Instant;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.stream.LongStream;
import com.aiagent.agent.config.properties.ConversationCacheProperties;
import com.aiagent.agent.conversation.cache.ConversationCacheMessage;
import com.aiagent.agent.conversation.cache.RedisContextCache;
import com.aiagent.agent.conversation.service.ConversationCacheService;
import org.springframework.data.redis.core.script.RedisScript;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** 使用独立 Redis 进程验证真实原子脚本；通过 TEST_REDIS_SERVER 指定可执行文件。 */
@EnabledIfEnvironmentVariable(named = "TEST_REDIS_SERVER", matches = ".+")
class ProblemContextCacheTests {
    private static Process redisProcess;
    private static LettuceConnectionFactory connection;
    private static StringRedisTemplate redis;
    private final UserRequestContext user = new UserRequestContext("tenant", "user");
    private ProblemContextCacheService cache;

    @BeforeAll
    static void startRedis() throws Exception {
        int port;
        try (ServerSocket available = new ServerSocket(0)) {
            port = available.getLocalPort();
        }
        redisProcess = new ProcessBuilder(System.getenv("TEST_REDIS_SERVER"), "--bind", "127.0.0.1",
            "--port", Integer.toString(port), "--save", "", "--appendonly", "no")
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        waitForRedis(port);
        connection = new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1", port));
        connection.afterPropertiesSet();
        connection.start();
        redis = new StringRedisTemplate(connection);
        redis.afterPropertiesSet();
    }

    /** 等待本测试独立进程监听端口，不连接用户现有 Redis。 */
    private static void waitForRedis(int port) throws Exception {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline && redisProcess.isAlive()) {
            try (Socket socket = new Socket("127.0.0.1", port)) {
                return;
            } catch (java.io.IOException exception) {
                Thread.sleep(20);
            }
        }
        throw new IllegalStateException("测试 Redis 未启动");
    }

    @AfterAll
    static void stopRedis() throws Exception {
        if (connection != null) {
            connection.destroy();
        }
        if (redisProcess != null) {
            redisProcess.destroy();
            if (!redisProcess.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                redisProcess.destroyForcibly();
            }
        }
    }

    @BeforeEach
    void clearTestCache() {
        try (var client = connection.getConnection()) {
            client.serverCommands().flushDb();
        }
        cache = new ProblemContextCacheService(redis, new AgentRedisKeys(), new ConversationProperties(),
            new ObjectMapper());
    }

    /** 恢复压缩结果，只追加尚未缓存的事件。 */
    @Test
    void shouldRestoreCompressedContentAndAppendOnlyNewEvents() {
        cache.replace(user, data(1, 3, List.of()));
        cache.append(user, List.of(event(4), event(5)));
        cache.append(user, List.of(event(4), event(5)));
        ProblemContextData result = cache.load(user, "conversation", "problem", 5).orElseThrow();
        assertThat(result.getContext().getVersion()).isEqualTo(1);
        assertThat(result.getContext().getUpdatedAt()).isEqualTo(Instant.parse("2026-09-20T00:00:00Z"));
        assertThat(result.getEvents()).extracting(ConversationEventEntity::getSequenceNo).containsExactly(4L, 5L);
        assertThat(result.getEvents().get(0).getSnapshotKey()).isEqualTo("snapshot");
    }

    /** 事件断档后不能被后续追加恢复成有效缓存。 */
    @Test
    void shouldRejectMissingEventsEvenWhenLaterAppendSucceeds() {
        cache.replace(user, data(1, 3, List.of()));
        cache.append(user, List.of(event(5), event(6)));
        assertThat(cache.load(user, "conversation", "problem", 6)).isEmpty();
        cache.replace(user, data(1, 3, List.of(event(4), event(5), event(6))));
        assertThat(cache.load(user, "conversation", "problem", 6)).isPresent();
    }

    /** 任一正式键缺失都应回源。 */
    @Test
    void shouldDetectMissingEventListAndMissingMetadata() {
        cache.replace(user, data(1, 3, List.of(event(4))));
        redis.delete(key() + ":events");
        assertThat(cache.load(user, "conversation", "problem", 4)).isEmpty();
        cache.replace(user, data(1, 3, List.of(event(4))));
        redis.delete(key() + ":context");
        assertThat(cache.load(user, "conversation", "problem", 4)).isEmpty();
    }

    /** 迟到重建不能覆盖较新版本或较新事件。 */
    @Test
    void shouldKeepNewerVersionAndNewerEventsAgainstLateReplacement() {
        cache.replace(user, data(2, 5, List.of()));
        cache.replace(user, data(1, 3, List.of()));
        assertThat(cache.load(user, "conversation", "problem", 5).orElseThrow()
            .getContext().getVersion()).isEqualTo(2);
        cache.append(user, List.of(event(6)));
        cache.replace(user, data(2, 5, List.of()));
        assertThat(cache.load(user, "conversation", "problem", 6).orElseThrow().getEvents()).hasSize(1);
    }

    /** 压缩覆盖旧事件，并保持问题、租户隔离。 */
    @Test
    void shouldReplaceCoveredEventsAndKeepTenantAndProblemIsolation() {
        cache.replace(user, data(1, 3, List.of(event(4), event(5))));
        cache.replace(user, data(2, 5, List.of()));
        assertThat(cache.load(user, "conversation", "problem", 5).orElseThrow().getEvents()).isEmpty();
        assertThat(cache.load(new UserRequestContext("other", "user"), "conversation", "problem", 5)).isEmpty();
        assertThat(cache.load(user, "conversation", "other", 5)).isEmpty();
        assertThat(redis.getExpire(key() + ":context")).isPositive();
    }

    /** 损坏正文不能被当成可用上下文。 */
    @Test
    void shouldTreatMalformedContentAsCacheMiss() {
        cache.replace(user, data(1, 3, List.of()));
        redis.opsForHash().put(key() + ":context", "context", "{broken");
        assertThat(cache.load(user, "conversation", "problem", 3)).isEmpty();
    }

    /** 旧结构失效后允许用新结构重新缓存。 */
    @Test
    void shouldRebuildOldCacheSoExistingSummariesCanBeUsed() {
        cache.replace(user, data(0, 0, List.of(event(1))));
        redis.opsForHash().delete(key() + ":context", "cache_layout");
        assertThat(cache.load(user, "conversation", "problem", 1)).isEmpty();
        cache.replace(user, data(0, 1, List.of()));
        assertThat(cache.load(user, "conversation", "problem", 1)).isPresent();
    }

    /** 限制事件条数，后续压缩变小后恢复缓存命中。 */
    @Test
    void shouldBoundEventCountAndRecoverAfterNewCompression() {
        ConversationProperties properties = new ConversationProperties();
        properties.setMaxCachedMessages(2);
        cache = new ProblemContextCacheService(redis, new AgentRedisKeys(), properties, new ObjectMapper());
        cache.replace(user, data(1, 3, List.of(event(4), event(5))));
        assertThat(cache.load(user, "conversation", "problem", 5)).isPresent();
        cache.append(user, List.of(event(6), event(7)));
        assertThat(cache.load(user, "conversation", "problem", 7)).isEmpty();
        assertThat(redis.opsForList().size(key() + ":events")).isZero();
        cache.replace(user, data(2, 7, List.of()));
        cache.append(user, List.of(event(8)));
        assertThat(cache.load(user, "conversation", "problem", 8)).isPresent();
    }

    /** 超限重建不能发布部分事件。 */
    @Test
    void shouldRejectOversizedRebuildWithoutWritingPartialEvents() {
        List<ConversationEventEntity> events = LongStream.rangeClosed(1, 501).mapToObj(this::event).toList();
        cache.replace(user, data(1, 0, events));
        assertThat(cache.load(user, "conversation", "problem", 501)).isEmpty();
        assertThat(redis.hasKey(key() + ":events")).isFalse();
        assertThat(redis.keys("*:staging:*")).isEmpty();
    }

    /** 中文按字节计费，拒绝大事件后保持缓存失效。 */
    @Test
    void shouldMeasureChineseByUtf8BytesAndKeepInvalidCacheInvalid() {
        ConversationCacheProperties limits = new ConversationCacheProperties();
        limits.setMaxEntryBytes(1024);
        cache.configureCacheLimits(limits);
        cache.replace(user, data(1, 3, List.of()));
        ConversationEventEntity large = event(4);
        large.setContent("中".repeat(400));
        cache.append(user, List.of(large, event(5)));
        assertThat(cache.load(user, "conversation", "problem", 5)).isEmpty();
        assertThat(redis.hasKey(key() + ":events")).isFalse();
        assertThat(redis.getExpire(key() + ":context")).isPositive();
    }

    /** 条数未超限时仍检查累计字节数。 */
    @Test
    void shouldBoundAccumulatedBytesEvenBelowEventCountLimit() {
        cache.replace(user, data(1, 3, List.of()));
        for (long sequence = 4; sequence <= 11; sequence++) {
            ConversationEventEntity entry = event(sequence);
            entry.setContent("a".repeat(60000));
            cache.append(user, List.of(entry));
        }
        assertThat(cache.load(user, "conversation", "problem", 11)).isPresent();
        ConversationEventEntity last = event(12);
        last.setContent("a".repeat(60000));
        cache.append(user, List.of(last));
        assertThat(cache.load(user, "conversation", "problem", 12)).isEmpty();
        assertThat(redis.hasKey(key() + ":events")).isFalse();
    }

    /** 拒绝超大压缩正文，同时保护较新缓存。 */
    @Test
    void shouldRejectLargeCompressedContentAndPreserveNewerCache() {
        cache.replace(user, data(2, 5, List.of()));
        ProblemContextData large = data(1, 3, List.of());
        large.getContext().setHistoryJson("中".repeat(200000));
        cache.replace(user, large);
        assertThat(cache.load(user, "conversation", "problem", 5)).isPresent();
        large.getContext().setVersion(3);
        cache.replace(user, new ProblemContextData(large.getContext(), List.of(), 6));
        assertThat(cache.load(user, "conversation", "problem", 6)).isEmpty();
        assertThat(redis.opsForHash().hasKey(key() + ":context", "context")).isFalse();
    }

    /** 批量读写同时受条数与字节约束，结束后清理暂存键。 */
    @Test
    void shouldPageByBothCountAndBytesAndRemoveStagingKeys() {
        ConversationCacheProperties limits = smallBatches();
        List<String> keys = List.of("{bounded}:metadata", "{bounded}:messages");
        InterceptingRedisTemplate observed = new InterceptingRedisTemplate();
        List<Long> uploadedCounts = new ArrayList<>();
        observed.after("stage", (script, scriptKeys) ->
            uploadedCounts.add(redis.opsForList().size(scriptKeys.get(0))));
        RedisContextCache store = new RedisContextCache(observed, limits, 500, Duration.ofMinutes(1));
        List<String> entries = List.of("a".repeat(700), "b".repeat(400), "c".repeat(400), "d".repeat(400));
        store.replace(keys, Map.of("version", "1", "last_sequence", "4"), entries);
        assertThat(uploadedCounts).containsExactly(1L, 3L, 4L);
        AtomicInteger pages = new AtomicInteger();
        observed.after("page", (script, scriptKeys) -> pages.incrementAndGet());
        assertThat(store.load(keys).orElseThrow().getEntries()).containsExactlyElementsOf(entries);
        assertThat(pages.get()).isEqualTo(3);
        assertThat(redis.keys("*:staging:*")).isEmpty();
    }

    /** 读取期间发生追加时不能返回混合版本。 */
    @Test
    void shouldRejectMixedVersionsWhenAppendHappensBetweenReadPages() {
        cache.replace(user, data(1, 3, List.of(event(4), event(5))));
        InterceptingRedisTemplate observed = new InterceptingRedisTemplate();
        observed.after("page", (script, scriptKeys) -> cache.append(user, List.of(event(6))));
        RedisContextCache store = new RedisContextCache(observed, smallBatches(), 500, Duration.ofMinutes(1));
        assertThat(store.load(List.of(key() + ":context", key() + ":events"))).isEmpty();
        assertThat(cache.load(user, "conversation", "problem", 6)).isPresent();
    }

    /** 暂存期间发生追加时拒绝旧数据发布。 */
    @Test
    void shouldNotPublishWhenConcurrentAppendMakesStagingObsolete() {
        cache.replace(user, data(1, 3, List.of()));
        InterceptingRedisTemplate observed = new InterceptingRedisTemplate();
        observed.after("stage", (script, scriptKeys) -> cache.append(user, List.of(event(4), event(5))));
        ProblemContextCacheService rebuilding = new ProblemContextCacheService(observed, new AgentRedisKeys(),
            new ConversationProperties(), new ObjectMapper());
        rebuilding.replace(user, data(1, 3, List.of(event(4))));
        assertThat(cache.load(user, "conversation", "problem", 5).orElseThrow().getEvents()).hasSize(2);
        assertThat(redis.keys("*:staging:*")).isEmpty();
    }

    /** 暂存内容丢失时保留之前完整发布的缓存。 */
    @Test
    void shouldKeepPreviousCacheWhenStagingExpiresOrFails() {
        cache.replace(user, data(1, 3, List.of()));
        InterceptingRedisTemplate observed = new InterceptingRedisTemplate();
        observed.after("stage", (script, scriptKeys) -> {
            assertThat(redis.getExpire(scriptKeys.get(0))).isBetween(1L, 60L);
            redis.unlink(scriptKeys.get(0));
        });
        ProblemContextCacheService rebuilding = new ProblemContextCacheService(observed, new AgentRedisKeys(),
            new ConversationProperties(), new ObjectMapper());
        rebuilding.replace(user, data(1, 3, List.of(event(4))));
        assertThat(cache.load(user, "conversation", "problem", 3)).isPresent();
        assertThat(cache.load(user, "conversation", "problem", 4)).isEmpty();
    }

    /** 分页期间元数据过期必须回源。 */
    @Test
    void shouldMissIfMetadataExpiresDuringPagedRead() {
        cache.replace(user, data(1, 3, List.of(event(4))));
        InterceptingRedisTemplate observed = new InterceptingRedisTemplate();
        observed.after("page", (script, scriptKeys) -> redis.unlink(scriptKeys.get(0)));
        RedisContextCache store = new RedisContextCache(observed, smallBatches(), 500, Duration.ofMinutes(1));
        assertThat(store.load(List.of(key() + ":context", key() + ":events"))).isEmpty();
    }

    /** 旧大键直接异步清理，不传输完整正文。 */
    @Test
    void shouldDiscardLegacyBigKeysWithoutReadingTheirBodies() {
        redis.opsForHash().put(key() + ":context", "context", "中".repeat(200000));
        redis.opsForList().rightPushAll(key() + ":events", LongStream.range(0, 1000).mapToObj(n -> "old").toList());
        assertThat(cache.load(user, "conversation", "problem", 3)).isEmpty();
        assertThat(redis.hasKey(key() + ":context")).isFalse();
        assertThat(redis.hasKey(key() + ":events")).isFalse();
    }

    /** 重启后缩小容量配置也能限制已有缓存。 */
    @Test
    void shouldEnforceReducedLimitsAfterRestart() {
        ConversationEventEntity entry = event(4);
        entry.setContent("a".repeat(2000));
        cache.replace(user, data(1, 3, List.of(entry)));
        assertThat(cache.load(user, "conversation", "problem", 4)).isPresent();
        cache.configureCacheLimits(smallBatches());
        assertThat(cache.load(user, "conversation", "problem", 4)).isEmpty();
        assertThat(redis.hasKey(key() + ":events")).isFalse();
    }

    /** 旧会话缓存同样限额，并能复用摘要恢复。 */
    @Test
    void shouldBoundOriginalCacheAndReuseSummaryAfterRebuild() {
        ConversationProperties properties = new ConversationProperties();
        properties.setMaxCachedMessages(2);
        ConversationCacheService original = originalCache(properties);
        original.appendMessages(user, "conversation", List.of(message(1), message(2)));
        assertThat(original.loadRecentMessages(user, "conversation").messages()).hasSize(2);
        original.appendMessages(user, "conversation", List.of(message(3), message(4)));
        assertThat(original.loadRecentMessages(user, "conversation").cacheValid()).isFalse();
        original.updateSummary(user, "conversation", "摘要", "工具摘要", 2);
        assertThat(original.loadRecentMessages(user, "conversation").cacheValid()).isFalse();
        original.rebuildCache(user, "conversation", List.of(message(1), message(2), message(3), message(4)),
            "摘要", "工具摘要", 2);
        var result = original.loadRecentMessages(user, "conversation");
        assertThat(result.cacheValid()).isTrue();
        assertThat(result.messages()).extracting(ConversationCacheMessage::sequenceNo).containsExactly(3L, 4L);
        assertThat(result.summary()).isEqualTo("摘要");
        assertThat(result.toolSummary()).isEqualTo("工具摘要");
    }

    /** 旧缓存不能写入超大摘要或超大消息。 */
    @Test
    void shouldRejectOversizedSummaryAndOversizedOriginalMessages() {
        ConversationCacheService original = originalCache(new ConversationProperties());
        original.rebuildCache(user, "conversation", List.of(message(1)), "原摘要", "工具摘要", 0);
        original.updateSummary(user, "conversation", "中".repeat(200000), "", 1);
        original.appendMessages(user, "conversation", List.of(message(2)));
        assertThat(original.loadRecentMessages(user, "conversation").cacheValid()).isFalse();
        ConversationCacheMessage large = new ConversationCacheMessage(3L, 3, "task", null,
            "ASSISTANT", "COMPLETED", "x".repeat(70000), true);
        original.rebuildCache(user, "conversation", List.of(message(1), message(2), large), "", "", 0);
        assertThat(original.loadRecentMessages(user, "conversation").cacheValid()).isFalse();
        assertThat(redis.hasKey(new AgentRedisKeys().conversationMessagesKey(user, "conversation"))).isFalse();
    }

    /** 更新文本摘要时保留工具摘要，拒绝迟到的旧重建。 */
    @Test
    void shouldKeepToolSummaryAndRejectStaleSummaryRebuild() {
        ConversationCacheService original = originalCache(new ConversationProperties());
        original.rebuildCache(user, "conversation", List.of(message(1), message(2)), "第一版", "工具摘要", 0);
        original.updateSummary(user, "conversation", "第二版", "", 1);
        original.rebuildCache(user, "conversation", List.of(message(1), message(2)), "旧版本", "", 0);
        var result = original.loadRecentMessages(user, "conversation");
        assertThat(result.summary()).isEqualTo("第二版");
        assertThat(result.toolSummary()).isEqualTo("工具摘要");
    }

    /** 问题事件不在旧会话缓存重复存储。 */
    @Test
    void shouldNotDuplicateProblemEventsIntoOriginalConversationCache() {
        ConversationCacheService original = originalCache(new ConversationProperties());
        original.appendEvents(user, "conversation", List.of(event(1)));
        assertThat(redis.hasKey(new AgentRedisKeys().conversationMessagesKey(user, "conversation"))).isFalse();
        assertThat(redis.hasKey(new AgentRedisKeys().conversationMetadataKey(user, "conversation"))).isFalse();
    }

    /** 上传异常后不提供残缺内容，后续可以完整恢复。 */
    @Test
    void shouldNotReturnPartialCacheAfterUploadFailure() {
        cache.replace(user, data(1, 3, List.of()));
        InterceptingRedisTemplate failing = new InterceptingRedisTemplate();
        failing.after("stage", (script, scriptKeys) -> {
            throw new IllegalStateException("模拟暂存写入后网络失败");
        });
        ProblemContextCacheService rebuilding = new ProblemContextCacheService(failing, new AgentRedisKeys(),
            new ConversationProperties(), new ObjectMapper());
        rebuilding.replace(user, data(1, 3, List.of(event(4), event(5))));
        cache.append(user, List.of(event(6)));
        assertThat(cache.load(user, "conversation", "problem", 6)).isEmpty();
        assertThat(redis.keys("*:staging:*")).isEmpty();
        cache.replace(user, data(2, 6, List.of()));
        assertThat(cache.load(user, "conversation", "problem", 6)).isPresent();
    }

    /** 旧会话缓存重建不能覆盖并发更新的摘要。 */
    @Test
    void shouldPreserveConcurrentSummaryUpdateDuringOriginalCacheRebuild() {
        ConversationCacheService original = originalCache(new ConversationProperties());
        original.rebuildCache(user, "conversation", List.of(message(1), message(2)), "第一版", "旧工具", 0);
        InterceptingRedisTemplate observed = new InterceptingRedisTemplate();
        observed.after("stage", (script, scriptKeys) ->
            original.updateSummary(user, "conversation", "并发摘要", "新工具", 1));
        ConversationCacheService rebuilding = new ConversationCacheService(Clock.systemUTC(), observed,
            new AgentRedisKeys(), new ConversationProperties(), new ObjectMapper());
        rebuilding.rebuildCache(user, "conversation", List.of(message(1), message(2)), "旧摘要", "旧工具", 0);
        assertThat(original.loadRecentMessages(user, "conversation").summary()).isEqualTo("并发摘要");
        assertThat(original.loadRecentMessages(user, "conversation").toolSummary()).isEqualTo("新工具");
    }

    /** 摘要单独未超限，但和消息合计超限也应拒绝。 */
    @Test
    void shouldRejectSummaryWhenCombinedSizeExceedsLimit() {
        ConversationCacheService original = originalCache(new ConversationProperties());
        String body = "x".repeat(60000);
        List<ConversationCacheMessage> messages = LongStream.rangeClosed(1, 8).mapToObj(sequence ->
            new ConversationCacheMessage(sequence, sequence, "task", null, "ASSISTANT", "COMPLETED", body, true))
            .toList();
        original.rebuildCache(user, "conversation", messages, "", "", 0);
        assertThat(original.loadRecentMessages(user, "conversation").cacheValid()).isTrue();
        original.updateSummary(user, "conversation", "s".repeat(60000), "", 1);
        assertThat(original.loadRecentMessages(user, "conversation").cacheValid()).isFalse();
        assertThat(redis.hasKey(new AgentRedisKeys().conversationMessagesKey(user, "conversation"))).isFalse();
    }

    /** 发现超限立即停止序列化，避免额外复制历史。 */
    @Test
    void shouldStopSerializationAsSoonAsCacheCannotFit() {
        RedisContextCache store = new RedisContextCache(redis, smallBatches(), 500, Duration.ofMinutes(1));
        AtomicInteger serialized = new AtomicInteger();
        store.replace(List.of("{serialize}:metadata", "{serialize}:messages"),
            Map.of("version", "1", "last_sequence", "3"), List.of(1, 2, 3), value -> {
                serialized.incrementAndGet();
                return "x".repeat(2000);
            });
        assertThat(serialized.get()).isEqualTo(1);
        assertThat(redis.hasKey("{serialize}:messages")).isFalse();
        assertThat(redis.getExpire("{serialize}:metadata")).isPositive();
    }

    /** 创建原有短期记忆服务，验证两组缓存使用相同容量保护。 */
    private ConversationCacheService originalCache(ConversationProperties properties) {
        return new ConversationCacheService(Clock.systemUTC(), redis, new AgentRedisKeys(), properties,
            new ObjectMapper());
    }

    /** 构造小批次配置，让少量样本也能验证分页和字节边界。 */
    private ConversationCacheProperties smallBatches() {
        ConversationCacheProperties limits = new ConversationCacheProperties();
        limits.setBatchSize(2);
        limits.setBatchBytes(1024);
        limits.setMaxEntryBytes(1024);
        return limits;
    }

    /** 创建交替的用户和助手消息，保持可判断的轮次边界。 */
    private ConversationCacheMessage message(long sequence) {
        return new ConversationCacheMessage(sequence, sequence, "task", null,
            sequence % 2 == 1 ? "USER" : "ASSISTANT", "COMPLETED", "消息" + sequence, true);
    }

    /** 在真实 Redis 脚本边界注入确定的并发操作，避免依赖线程调度制造偶发测试。 */
    private static class InterceptingRedisTemplate extends StringRedisTemplate {
        private String watchedSha;
        private BiConsumer<RedisScript<?>, List<String>> callback;

        /** 复用测试独占连接，不接触用户 Redis。 */
        InterceptingRedisTemplate() {
            super(connection);
        }

        /** 指定需要注入操作的脚本。 */
        void after(String name, BiConsumer<RedisScript<?>, List<String>> callback) {
            this.watchedSha = RedisContextCache.script(name, Long.class).getSha1();
            this.callback = callback;
        }

        /** 先执行真实脚本，再在返回给业务层之前插入并发变更。 */
        @Override
        public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
            T result = super.execute(script, keys, args);
            if (script.getSha1().equals(watchedSha)) {
                callback.accept(script, keys);
            }
            return result;
        }
    }

    /** 创建数据库已提交的压缩结果和增量。 */
    private ProblemContextData data(long version, long covered, List<ConversationEventEntity> events) {
        ProblemContextEntity context = new ProblemContextEntity();
        context.setConversationId("conversation");
        context.setProblemId("problem");
        context.setVersion(version);
        context.setCoveredEventSequence(covered);
        context.setUpdatedAt(Instant.parse("2026-09-20T00:00:00Z"));
        return new ProblemContextData(context, events,
            events.isEmpty() ? covered : events.get(events.size() - 1).getSequenceNo());
    }

    /** 创建携带隐藏快照的缓存事件，验证序列化不丢字段。 */
    private ConversationEventEntity event(long sequence) {
        ConversationEventEntity event = new ConversationEventEntity();
        event.setConversationId("conversation");
        event.setProblemId("problem");
        event.setSequenceNo(sequence);
        event.setSnapshotKey("snapshot");
        return event;
    }

    /** 返回本测试问题缓存前缀，用于模拟单个键过期。 */
    private String key() {
        return new AgentRedisKeys().conversationMetadataKey(user, "conversation") + ":problem:problem";
    }
}
