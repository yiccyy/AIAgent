package com.aiagent.agent.config.properties;

import java.time.Duration;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** 权限基础设施容量，启动绑定、重启生效；按吞吐和下游预算推导线程数与队列容量。 */
@Getter
@Setter
@Validated
@ConfigurationProperties(prefix = "app.permission-execution")
public class PermissionExecutionProperties {

    /** 初始容量假设：单实例峰值每秒二十次检查，部署时以压测结果替换。 */
    @Min(1)
    private int peakRequestsPerSecond = 20;
    /** 初始容量假设：权限操作 P95 为二百毫秒，线程需求为吞吐乘以耗时。 */
    @NotNull
    private Duration p95Duration = Duration.ofMillis(200);
    /** 整个部署共享的下游并发预算，必须由下游同时实施限流保护。 */
    @Min(1)
    private int downstreamConcurrency = 32;
    /** 按最大部署实例数分配本地预算，扩容前必须同步修改。 */
    @Min(1)
    private int instanceCount = 2;
    /** 单实例权限 HTTP 客户端可使用的连接数上限。 */
    @Min(1)
    private int connectionLimit = 16;
    /** 容器 CPU 配额，用于约束线程规模；每核最多四个等待型工作线程。 */
    @Min(1)
    private int cpuCores = 2;
    @NotNull
    private Duration maxQueueWait = Duration.ofMillis(250);
    /** 一次权限操作的执行预算，同时约束冷加载租约与分页总耗时。 */
    @NotNull
    private Duration operationTimeout = Duration.ofSeconds(10);
    @NotNull
    private Duration shutdownTimeout = Duration.ofSeconds(10);

    /** 取吞吐需求、下游单实例预算、连接池及容器线程预算中的最小值。 */
    public int workerCount() {
        int demand = Math.max(1, (int) Math.ceil(peakRequestsPerSecond * p95Duration.toMillis() / 1000.0));
        return Math.min(demand, Math.min(downstreamConcurrency / instanceCount,
            Math.min(connectionLimit, (int) Math.min(Integer.MAX_VALUE, cpuCores * 4L))));
    }

    /** 队列仅容纳最大排队时间内的预计到达量，不额外放大突发流量。 */
    public int queueCapacity() {
        return Math.max(1, (int) Math.ceil(peakRequestsPerSecond * maxQueueWait.toMillis() / 1000.0));
    }

    /** 拒绝无法分配单实例预算或没有有限等待时间的配置。 */
    @AssertTrue(message = "权限执行预算必须为正且下游并发预算不得小于最大实例数")
    public boolean isBudgetValid() {
        return instanceCount > 0 && downstreamConcurrency >= instanceCount
            && positive(p95Duration) && positive(maxQueueWait) && positive(operationTimeout)
            && positive(shutdownTimeout);
    }

    /** 使用毫秒级下限，防止正的纳秒时长在超时转换后变为零。 */
    private boolean positive(Duration value) {
        return value != null && value.toMillis() > 0;
    }
}
