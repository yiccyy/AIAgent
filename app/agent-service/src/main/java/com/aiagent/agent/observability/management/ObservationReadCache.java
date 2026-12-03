package com.aiagent.agent.observability.management;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 短时聚合缓存降低重复刷新开销，鉴权、审计和任务明细始终读取真实数据库。 */
@Component
@ConditionalOnProperty(name = "app.observability.enabled", havingValue = "true")
public class ObservationReadCache {
    private final Cache<String, Object> cache;

    /** 缓存按时间和数量双重限制，不能随筛选组合无限增长。 */
    public ObservationReadCache(ObservationProperties properties) {
        if (properties.getReadCacheTtl().isNegative() || properties.getReadCacheTtl().isZero()
            || properties.getReadCacheMaxSize() < 1) {
            throw new IllegalArgumentException("观测缓存存活时间和条目上限必须为正数");
        }
        cache = Caffeine.newBuilder().maximumSize(properties.getReadCacheMaxSize())
            .expireAfterWrite(properties.getReadCacheTtl()).build();
    }

    /**
     * 1、规范化有界时间与筛选；2、以可信租户隔离缓存；3、合并相同聚合请求。
     * 加载失败不写入缓存；响应保留原始 asOf，不能把缓存命中时刻当作数据采集时间。
     */
    public Object read(ObservationAdmin admin, String resource, Map<String, String> input, Supplier<Object> loader) {
        ObservationRange range = new ObservationRange(input);
        Map<String, String> filters = new TreeMap<>();
        for (String field : java.util.List.of("purpose", "provider", "model", "metric", "step")) {
            if (input.containsKey(field)) {
                filters.put(field, input.get(field));
            }
        }
        String key = admin.getTenantId() + "|" + resource + "|"
            + range.fingerprint(admin.getTenantId(), resource) + "|" + ObservationCrypto.hash(filterKey(filters));
        return cache.get(key, ignored -> loader.get());
    }

    /** 人工结果更新后立即失效本租户聚合，其他租户缓存不会混入或被清空。 */
    public void invalidateTenant(String tenant) {
        String prefix = tenant + "|";
        cache.asMap().keySet().removeIf(key -> key.startsWith(prefix));
    }

    /** 长度前缀消除模型名含逗号或分隔符时的组合歧义，不能直接依赖Map.toString。 */
    private String filterKey(Map<String, String> filters) {
        return filters.entrySet().stream().map(entry -> entry.getKey() + ":" + entry.getValue().length()
            + ":" + entry.getValue()).collect(java.util.stream.Collectors.joining("|"));
    }
}
