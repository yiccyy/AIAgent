package com.aiagent.agent.config.properties;

import java.time.Duration;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** 服务权限缓存策略；缓存只存授权 appid，禁止保存用户凭证。 */
@Getter
@Setter
@Validated
@ConfigurationProperties(prefix = "app.permission")
public class PermissionProperties {

    /** 固定五分钟刷新窗口，读取命中不续期。 */
    @NotNull
    private Duration cacheTtl = Duration.ofMinutes(5);
    /** 每页最多约 80 KiB 标识内容，避免一次写入全部权限占用 Redis。 */
    @Min(1)
    @Max(500)
    private int pageSize = 500;
    /** 限制单用户总关系数，完整集合超过预算时不发布任何部分结果。 */
    @Min(1)
    private int maxAppCount = 100000;
    /** 限制无进展分页；与服务数上限分别检查，避免空页游标无限循环。 */
    @Min(1)
    private int maxPages = 200;

    /** 限制授权快照最长五分钟，防止配置误改造成长期沿用旧权限。 */
    @AssertTrue(message = "权限缓存有效期必须大于零且不超过五分钟")
    public boolean isCacheTtlValid() {
        return cacheTtl != null && !cacheTtl.isNegative() && !cacheTtl.isZero()
            && cacheTtl.compareTo(Duration.ofMinutes(5)) <= 0;
    }
}
