package com.aiagent.sandbox.observability;

import com.aiagent.sandbox.runtime.SandboxRuntime;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/** 将当前沙箱运行时及其控制面可用性暴露到服务健康检查。 */
@Component
public class SandboxRuntimeHealthIndicator implements HealthIndicator {

    private final SandboxRuntime sandboxRuntime;

    public SandboxRuntimeHealthIndicator(SandboxRuntime sandboxRuntime) {
        this.sandboxRuntime = sandboxRuntime;
    }

    @Override
    public Health health() {
        if (sandboxRuntime.isAvailable()) {
            return Health.up().withDetail("runtime", sandboxRuntime.getName()).build();
        }
        return Health.down().withDetail("runtime", sandboxRuntime.getName())
            .withDetail("reason", "沙箱运行时控制面当前不可用").build();
    }
}
