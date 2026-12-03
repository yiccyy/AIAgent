package com.aiagent.agent.observability.management;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** 聚合缓存不能跨租户复用、吞掉失败或阻止人工反馈立即可见。 */
class ObservationReadCacheTests {
    private final ObservationReadCache cache = new ObservationReadCache(new ObservationProperties());
    private final Map<String, String> range = Map.of("from", "2026-11-01T00:00:00Z",
        "to", "2026-11-02T00:00:00Z");

    /** 相同范围合并加载，切换租户、模式或用途都会读取各自结果。 */
    @Test
    void separatesTenantResourceAndFilters() {
        AtomicInteger calls = new AtomicInteger();
        ObservationAdmin first = admin("tenant-1");
        assertThat(cache.read(first, "overview", range, calls::incrementAndGet)).isEqualTo(1);
        assertThat(cache.read(first, "overview", range, calls::incrementAndGet)).isEqualTo(1);
        assertThat(cache.read(admin("tenant-2"), "overview", range, calls::incrementAndGet)).isEqualTo(2);
        assertThat(cache.read(first, "usage", range, calls::incrementAndGet)).isEqualTo(3);
        Map<String, String> filtered = new java.util.HashMap<>(range);
        filtered.put("purpose", "EVALUATION");
        assertThat(cache.read(first, "usage", filtered, calls::incrementAndGet)).isEqualTo(4);
    }

    /** 写后失效只清理目标租户，异常结果不会污染下一次有效查询。 */
    @Test
    void invalidatesOnlyChangedTenantAndNeverCachesFailure() {
        AtomicInteger calls = new AtomicInteger();
        cache.read(admin("tenant-1"), "overview", range, calls::incrementAndGet);
        cache.read(admin("tenant-2"), "overview", range, calls::incrementAndGet);
        cache.invalidateTenant("tenant-1");
        assertThat(cache.read(admin("tenant-2"), "overview", range, calls::incrementAndGet)).isEqualTo(2);
        assertThat(cache.read(admin("tenant-1"), "overview", range, calls::incrementAndGet)).isEqualTo(3);
        assertThatThrownBy(() -> cache.read(admin("tenant-3"), "overview", range, () -> {
            throw new IllegalStateException("独立测试故障");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(cache.read(admin("tenant-3"), "overview", range, calls::incrementAndGet)).isEqualTo(4);
    }

    /** 管理身份来自服务端测试对象，与浏览器自报租户无关。 */
    private ObservationAdmin admin(String tenant) {
        return new ObservationAdmin(1L, "observer", tenant, "test-token-hash");
    }
}
