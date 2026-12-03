package com.aiagent.mcp.config.properties;

import jakarta.annotation.PostConstruct;
import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 独立 Mock 日志索引库配置；默认关闭，修改后重启生效。 */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.mock-log")
public class MockLogProperties {

    private boolean enabled;
    /** 不带扩展名的 H2 数据库绝对路径，不接受任意 JDBC 参数。 */
    private String databasePath = "";
    /** 仅供功能准备：候选 10 次/秒 × 0.2 秒占用时间 = 2 个查询线程；不是压测容量结论。 */
    private int workerCount = 2;
    /** 同一候选速率 × 0.2 秒排队预算 = 2 个等待位置。 */
    private int queueCapacity = 2;
    private Duration maxQueueWait = Duration.ofMillis(200);
    private Duration operationTimeout = Duration.ofSeconds(10);
    private int sqlTimeoutSeconds = 5;
    private int maxTraceLogs = 1000;
    /** 按分钟平移只读快照的查询与结果时间，使长时间功能验证仍可使用 now 时间窗。 */
    private boolean movingTimeEnabled = true;

    /** 开启时校验路径与所有资源边界；关闭时不要求存在压测数据文件。 */
    @PostConstruct
    public void validate() {
        if (!enabled) {
            return;
        }
        if (databasePath == null || databasePath.isBlank() || databasePath.contains(";")
            || !java.nio.file.Path.of(databasePath).isAbsolute() || workerCount < 1 || queueCapacity < 0
            || sqlTimeoutSeconds < 1 || maxTraceLogs < 1 || maxTraceLogs > 10000
            || maxQueueWait == null || maxQueueWait.isNegative() || maxQueueWait.isZero()
            || operationTimeout == null || operationTimeout.compareTo(maxQueueWait) <= 0) {
            throw new IllegalArgumentException("Mock 日志索引库配置无效");
        }
    }
}
