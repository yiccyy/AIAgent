package com.aiagent.agent.config.properties;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

/** Redis 上下文缓存容量保护，启动时绑定，修改后重启生效。 */
@Getter
@Setter
@Validated
@Component
@ConfigurationProperties(prefix = "app.conversation-cache")
public class ConversationCacheProperties {
    /** 两个正式键合计的 UTF-8 内容上限，不包含 Redis 对象管理开销。 */
    @Min(1024)
    @Max(1048576)
    private int maxBytes = 524288;

    /** 单条事件上限；完整压缩内容单独受总容量限制。 */
    @Min(256)
    @Max(65536)
    private int maxEntryBytes = 65536;

    /** 每批最多处理的事件数，避免长时间占用 Redis。 */
    @Min(1)
    @Max(100)
    private int batchSize = 50;

    /** 每批事件的字节上限，同时约束批量上传和读取。 */
    @Min(256)
    @Max(65536)
    private int batchBytes = 65536;

    /** 校验容量关系，避免合法单条事件无法上传。 */
    @AssertTrue(message = "缓存容量必须满足：单条上限 <= 批次上限 <= 总容量上限")
    public boolean isCapacityValid() {
        return maxEntryBytes <= batchBytes && batchBytes <= maxBytes;
    }
}
