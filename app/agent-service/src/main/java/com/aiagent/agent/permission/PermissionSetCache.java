package com.aiagent.agent.permission;

import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.properties.PermissionExecutionProperties;
import com.aiagent.agent.config.properties.PermissionProperties;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/** 完整授权集合缓存，按页暂存、完整后原子发布；鉴权只读取成员关系，不下载整个集合。 */
@Component
public class PermissionSetCache {

    private static final DefaultRedisScript<Long> CHECK = script("check");
    private static final DefaultRedisScript<Long> STAGE = script("stage");
    private static final DefaultRedisScript<Long> PUBLISH = script("publish");
    private static final DefaultRedisScript<Long> RELEASE = script("release");
    private final StringRedisTemplate redis;
    private final CompanyPermissionClient client;
    private final PermissionProperties properties;
    private final PermissionExecutionProperties executionProperties;
    private final MeterRegistry metrics;

    /** 注入缓存与分页接口；所有方法由权限专用线程池调用。 */
    public PermissionSetCache(StringRedisTemplate redis, CompanyPermissionClient client,
        PermissionProperties properties, PermissionExecutionProperties executionProperties, MeterRegistry metrics) {
        this.redis = redis;
        this.client = client;
        this.properties = properties;
        this.executionProperties = executionProperties;
        this.metrics = metrics;
    }

    /**
     * 1、原子检查缓存是否完整及目标成员；2、未命中时争取用户级加载权；
     * 3、完整加载并发布；4、再次检查。锁竞争有总超时，命中缓存不续期。
     */
    public boolean containsAll(UserRequestContext user, Set<String> appIds) {
        if (appIds.isEmpty() || appIds.stream().anyMatch(id -> !PermissionIds.validAppId(id))) {
            throw new IllegalArgumentException("必须指定有效的服务范围");
        }
        String key = PermissionIds.cacheKey(user);
        long deadline = System.nanoTime() + executionProperties.getOperationTimeout().toNanos();
        while (System.nanoTime() < deadline && !Thread.currentThread().isInterrupted()) {
            Long decision = redis.execute(CHECK, List.of(key), appIds.toArray());
            if (decision != null && decision >= 0) {
                metrics.counter("app.permission.cache.hit").increment();
                return decision == 1;
            }
            String owner = UUID.randomUUID().toString();
            if (Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key + ":lock", owner,
                executionProperties.getOperationTimeout()))) {
                load(user, key, owner, deadline);
            } else {
                awaitLoader();
            }
        }
        throw new PermissionUnavailableException("权限集合加载超时或已取消");
    }

    /** 加载者使用唯一临时集合，失败时不暴露部分权限；释放锁时核对持有者，防止删除新租约。 */
    private void load(UserRequestContext user, String key, String owner, long deadline) {
        String staging = key + ":loading:" + owner;
        long started = System.nanoTime();
        try {
            // 上次检查与抢锁之间可能已有其他实例完成加载，拿到锁后再查一次以避免重复回源。
            if (Boolean.TRUE.equals(redis.opsForSet().isMember(key, "@complete"))) {
                return;
            }
            metrics.counter("app.permission.cache.load").increment();
            stage(key, staging, owner, List.of());
            loadPages(user, key, staging, owner, deadline);
            long remaining = properties.getCacheTtl().toMillis()
                - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            if (remaining <= 0 || Thread.currentThread().isInterrupted() || System.nanoTime() >= deadline) {
                throw new PermissionUnavailableException("权限快照在发布前已经过期");
            }
            Long published = redis.execute(PUBLISH, List.of(key, staging, key + ":lock"), owner,
                Long.toString(remaining));
            if (!Long.valueOf(1).equals(published)) {
                throw new PermissionUnavailableException("权限集合加载权已失效");
            }
        } finally {
            try {
                redis.unlink(staging);
            } finally {
                redis.execute(RELEASE, List.of(key + ":lock"), owner);
            }
        }
    }

    /** 分页流式写入临时集合，限制条数、页数和快照版本，不在本地累积完整服务列表。 */
    private void loadPages(UserRequestContext user, String key, String staging, String owner, long deadline) {
        String cursor = null;
        String version = null;
        long count = 0;
        Set<String> cursors = new HashSet<>();
        for (int pageNumber = 0; pageNumber < properties.getMaxPages(); pageNumber++) {
            if (System.nanoTime() >= deadline || Thread.currentThread().isInterrupted()) {
                throw new PermissionUnavailableException("权限分页加载已停止");
            }
            PermissionPage page = client.queryPermissions(user, cursor, properties.getPageSize());
            validatePage(page, version);
            version = page.getSnapshotVersion();
            count += page.getAppIds().size();
            if (count > properties.getMaxAppCount()) {
                throw new PermissionUnavailableException("用户权限集合超过容量预算");
            }
            stage(key, staging, owner, page.getAppIds());
            cursor = page.getNextCursor();
            if (cursor == null || cursor.isBlank()) {
                return;
            }
            if (cursor.length() > 2048 || !cursors.add(cursor)) {
                throw new PermissionUnavailableException("权限分页游标没有前进");
            }
        }
        throw new PermissionUnavailableException("权限分页超过容量预算");
    }

    /** 权威接口的数据同样需要校验，避免分页中混入另一版本或不合法服务标识。 */
    private void validatePage(PermissionPage page, String version) {
        if (page == null || page.getSnapshotVersion() == null || page.getSnapshotVersion().isBlank()
            || page.getAppIds().size() > properties.getPageSize()
            || version != null && !version.equals(page.getSnapshotVersion())
            || page.getAppIds().stream().anyMatch(id -> !PermissionIds.validAppId(id))) {
            throw new PermissionUnavailableException("权限接口未返回一致的完整分页");
        }
    }

    /** 每页写入时验证加载权并设置临时键过期时间，空集合也保留可识别的完成标记。 */
    private void stage(String key, String staging, String owner, List<String> appIds) {
        List<String> args = new ArrayList<>(List.of(owner,
            Long.toString(executionProperties.getOperationTimeout().toMillis())));
        args.addAll(appIds);
        if (!Long.valueOf(1).equals(redis.execute(STAGE, List.of(key + ":lock", staging), args.toArray()))) {
            throw new PermissionUnavailableException("权限集合加载权已失效");
        }
    }

    /** 冷加载竞争只短暂等待，不忙循环；中断交由外层转换为本调用的不可用结果。 */
    private void awaitLoader() {
        try {
            Thread.sleep(20);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    /** Lua 脚本独立存放，保证空集合、缓存过期和成员判断在一次原子读取中完成。 */
    private static DefaultRedisScript<Long> script(String name) {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("redis/permission/" + name + ".lua"));
        script.setResultType(Long.class);
        return script;
    }
}
