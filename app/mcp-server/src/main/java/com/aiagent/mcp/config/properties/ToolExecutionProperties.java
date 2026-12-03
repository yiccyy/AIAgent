package com.aiagent.mcp.config.properties;

import jakarta.annotation.PostConstruct;
import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** MCP 工具执行租约和重复请求等待配置，修改后随服务重启生效。 */
@ConfigurationProperties(prefix = "app.tool-execution")
@Getter
@Setter
public class ToolExecutionProperties {

    /** 当前执行者失联后的接管等待时间。 */
    private Duration leaseDuration = Duration.ofSeconds(40);
    /** 重复请求等待原执行结果的最长时间。 */
    private Duration waitTimeout = Duration.ofSeconds(40);
    /** 重复请求读取原执行状态的间隔。 */
    private Duration pollInterval = Duration.ofMillis(200);

    /** 校验租约和等待预算，避免错误配置造成无限轮询或立即接管。 */
    @PostConstruct
    public void validate() {
        if (leaseDuration == null || leaseDuration.isNegative() || leaseDuration.isZero()
            || waitTimeout == null || waitTimeout.isNegative()
            || pollInterval == null || pollInterval.isNegative() || pollInterval.isZero()) {
            throw new IllegalArgumentException("MCP 工具执行时间配置必须为有效正数");
        }
    }
}
