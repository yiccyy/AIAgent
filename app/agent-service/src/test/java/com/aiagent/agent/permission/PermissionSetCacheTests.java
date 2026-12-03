package com.aiagent.agent.permission;

import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.properties.PermissionExecutionProperties;
import com.aiagent.agent.config.properties.PermissionProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 独立 Redis 进程验证真实 Lua、完整分页及跨实例加载；不访问用户已有缓存。 */
@EnabledIfEnvironmentVariable(named = "TEST_REDIS_SERVER", matches = ".+")
class PermissionSetCacheTests {

    private static Process process;
    private static LettuceConnectionFactory connection;
    private static StringRedisTemplate redis;
    private final UserRequestContext user = new UserRequestContext("tenant", "alice");
    private PermissionProperties properties;
    private PermissionExecutionProperties executionProperties;
    private AtomicInteger calls;

    /** 启动独立测试实例，使用系统分配端口且不写持久化文件。 */
    @BeforeAll
    static void startRedis() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        process = new ProcessBuilder(System.getenv("TEST_REDIS_SERVER"), "--bind", "127.0.0.1",
            "--port", Integer.toString(port), "--save", "", "--appendonly", "no")
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        awaitRedis(port);
        connection = new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1", port));
        connection.afterPropertiesSet();
        connection.start();
        redis = new StringRedisTemplate(connection);
        redis.afterPropertiesSet();
    }

    /** 只等待本测试启动的端口，不连接已有 Redis 服务。 */
    private static void awaitRedis(int port) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline && process.isAlive()) {
            try (Socket ignored = new Socket("127.0.0.1", port)) {
                return;
            } catch (java.io.IOException exception) {
                Thread.sleep(20);
            }
        }
        throw new IllegalStateException("测试 Redis 未启动");
    }

    /** 关闭客户端与独立进程，避免测试遗留线程或端口。 */
    @AfterAll
    static void stopRedis() throws Exception {
        if (connection != null) {
            connection.destroy();
        }
        if (process != null) {
            process.destroy();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        }
    }

    /** 每例只清理测试专属 Redis，保证集合和租约互不污染。 */
    @BeforeEach
    void setUp() {
        try (var client = connection.getConnection()) {
            client.serverCommands().flushDb();
        }
        properties = new PermissionProperties();
        properties.setPageSize(2);
        executionProperties = new PermissionExecutionProperties();
        calls = new AtomicInteger();
    }

    /** 多页权限全部加载后，命中与不命中都不再次回源，也不延长五分钟期限。 */
    @Test
    void shouldCacheCompleteSetAndNeverExtendTtl() {
        PermissionSetCache cache = cache(cursor -> cursor == null
            ? page(List.of("order", "payment"), "next") : page(List.of("stock"), null));
        assertThat(cache.containsAll(user, Set.of("stock"))).isTrue();
        Long before = redis.getExpire(PermissionIds.cacheKey(user), TimeUnit.MILLISECONDS);
        assertThat(cache.containsAll(user, Set.of("order", "payment"))).isTrue();
        assertThat(cache.containsAll(user, Set.of("other"))).isFalse();
        assertThat(calls.get()).isEqualTo(2);
        assertThat(redis.getExpire(PermissionIds.cacheKey(user), TimeUnit.MILLISECONDS))
            .isPositive().isLessThanOrEqualTo(before).isLessThanOrEqualTo(300000);
    }

    /** 没有任何服务授权也需要缓存，避免每次拒绝都查询权限系统。 */
    @Test
    void shouldCacheEmptyPermissions() {
        PermissionSetCache cache = cache(cursor -> page(List.of(), null));
        assertThat(cache.containsAll(user, Set.of("order"))).isFalse();
        assertThat(cache.containsAll(user, Set.of("payment"))).isFalse();
        assertThat(calls.get()).isEqualTo(1);
    }

    /** 第二页失败时，第一页的允许结果也不能被发布或使用。 */
    @Test
    void shouldNotPublishPartialPermissions() {
        PermissionSetCache cache = cache(cursor -> {
            if (cursor != null) {
                throw new PermissionUnavailableException("测试分页故障");
            }
            return page(List.of("order"), "next");
        });
        assertThatThrownBy(() -> cache.containsAll(user, Set.of("order")))
            .isInstanceOf(PermissionUnavailableException.class);
        assertThat(redis.hasKey(PermissionIds.cacheKey(user))).isFalse();
        assertThat(redis.hasKey(PermissionIds.cacheKey(user) + ":lock")).isFalse();
    }

    /** 不允许把不同时间点的分页结果拼成一份完整权限。 */
    @Test
    void shouldRejectMixedVersionsAndRepeatedCursor() {
        PermissionSetCache mixed = cache(cursor -> cursor == null ? page(List.of("order"), "next")
            : new PermissionPage(List.of("stock"), null, "version-2"));
        assertThatThrownBy(() -> mixed.containsAll(user, Set.of("order")))
            .isInstanceOf(PermissionUnavailableException.class);
        PermissionSetCache repeated = cache(cursor -> page(List.of("order"), "same"));
        assertThatThrownBy(() -> repeated.containsAll(user, Set.of("order")))
            .isInstanceOf(PermissionUnavailableException.class);
        assertThat(redis.hasKey(PermissionIds.cacheKey(user))).isFalse();
    }

    /** 超出条数上限时拒绝完整加载，不使用截断后的集合判断授权。 */
    @Test
    void shouldRejectOversizedSet() {
        properties.setMaxAppCount(1);
        PermissionSetCache cache = cache(cursor -> page(List.of("order", "stock"), null));
        assertThatThrownBy(() -> cache.containsAll(user, Set.of("order")))
            .isInstanceOf(PermissionUnavailableException.class);
        assertThat(redis.hasKey(PermissionIds.cacheKey(user))).isFalse();
    }

    /** 同名用户在不同租户中必须加载不同授权集合。 */
    @Test
    void shouldIsolateTenantsAndReloadExpiredSet() {
        PermissionSetCache cache = cache(cursor -> page(List.of("order"), null));
        assertThat(cache.containsAll(user, Set.of("order"))).isTrue();
        assertThat(cache.containsAll(new UserRequestContext("other", "alice"), Set.of("order"))).isTrue();
        redis.delete(PermissionIds.cacheKey(user));
        assertThat(cache.containsAll(user, Set.of("order"))).isTrue();
        assertThat(calls.get()).isEqualTo(3);
        assertThat(PermissionIds.cacheKey(new UserRequestContext("a:b", "c")))
            .isNotEqualTo(PermissionIds.cacheKey(new UserRequestContext("a", "b:c")));
    }

    /** 两个实例同时冷加载同一用户时，只由一个加载者访问权威服务。 */
    @Test
    void shouldMergeConcurrentLoadsAcrossInstances() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        PermissionSetCache cache = cache(cursor -> {
            started.countDown();
            await(release);
            return page(List.of("order"), null);
        });
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> cache.containsAll(user, Set.of("order")));
            assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
            var second = workers.submit(() -> cache.containsAll(user, Set.of("order")));
            release.countDown();
            assertThat(first.get(3, TimeUnit.SECONDS)).isTrue();
            assertThat(second.get(3, TimeUnit.SECONDS)).isTrue();
            assertThat(calls.get()).isEqualTo(1);
        } finally {
            release.countDown();
            workers.shutdownNow();
        }
    }

    /** 租约被其他加载者接管后，旧加载者不得发布迟到数据。 */
    @Test
    void shouldRejectStaleLoader() {
        PermissionSetCache cache = cache(cursor -> {
            redis.opsForValue().set(PermissionIds.cacheKey(user) + ":lock", "new-owner", Duration.ofSeconds(10));
            return page(List.of("order"), null);
        });
        assertThatThrownBy(() -> cache.containsAll(user, Set.of("order")))
            .isInstanceOf(PermissionUnavailableException.class);
        assertThat(redis.hasKey(PermissionIds.cacheKey(user))).isFalse();
        assertThat(redis.opsForValue().get(PermissionIds.cacheKey(user) + ":lock")).isEqualTo("new-owner");
    }

    /** 使用测试替身实现人工接入契约，不在生产代码中添加模拟授权。 */
    private PermissionSetCache cache(java.util.function.Function<String, PermissionPage> pages) {
        CompanyPermissionClient client = new CompanyPermissionClient() {
            @Override
            public PermissionPage queryPermissions(UserRequestContext current, String cursor, int pageSize) {
                calls.incrementAndGet();
                return pages.apply(cursor);
            }

            @Override
            public Set<String> resolveAppIds(UserRequestContext current, String tool, JsonNode arguments) {
                throw new UnsupportedOperationException("本测试不解析资源");
            }
        };
        return new PermissionSetCache(redis, client, properties, executionProperties, new SimpleMeterRegistry());
    }

    /** 构造同一快照下的一页数据。 */
    private PermissionPage page(List<String> ids, String cursor) {
        return new PermissionPage(ids, cursor, "version-1");
    }

    /** 等待测试屏障并保持中断语义。 */
    private void await(CountDownLatch latch) {
        try {
            if (!latch.await(2, TimeUnit.SECONDS)) {
                throw new IllegalStateException("测试屏障超时");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }
}
