package com.aiagent.mcp.config.properties;

import jakarta.annotation.PostConstruct;
import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** MCP 数据库线程池容量配置，仅在服务重启后生效。 */
@ConfigurationProperties(prefix = "app.mcp-database")
@Getter
@Setter
public class McpDatabaseProperties {

    /** 数据库并发上限不超过连接池容量。 */
    private int workerCount = 4;
    /** 等待队列只保留短时工作波次。 */
    private int queueCapacity = 8;
    /** 超时未开始的数据库操作应明确拒绝。 */
    private Duration maxQueueWait = Duration.ofMillis(200);
    /** 服务停机时等待在途操作完成的最长时间。 */
    private Duration shutdownTimeout = Duration.ofSeconds(30);

    /** 限制工作线程、队列和等待预算，避免错误配置绕开数据库容量保护。 */
    @PostConstruct
    public void validate() {
        if (workerCount < 1 || queueCapacity < 0 || maxQueueWait == null
            || maxQueueWait.isNegative() || maxQueueWait.isZero() || shutdownTimeout == null
            || shutdownTimeout.isNegative() || shutdownTimeout.isZero()) {
            throw new IllegalArgumentException("MCP 数据库线程池配置无效");
        }
    }
}
