package com.aiagent.agent.tool.mcp.service;

import com.aiagent.agent.config.properties.AppProperties.McpToolRegistryProperties;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.mcp.McpToolsChangedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

/** 负责后台刷新 MCP 工具列表，刷新失败时保留最近一次成功快照。 */
@Slf4j
@RequiredArgsConstructor
@Component
public class McpToolRegistryRefreshService {

    private final McpToolService mcpToolService;
    private final McpToolRegistryProperties properties;
    private final Sinks.Many<String> refreshRequests = Sinks.many().multicast().directBestEffort();
    private volatile boolean stopping;
    private Disposable refreshLoop;

    /** 启动步骤：1、计算多实例随机预热延迟；2、按固定周期刷新；
     * 3、保存后台订阅句柄。 */
    @PostConstruct
    public void startRefreshLoop() {
        Duration initialDelay = randomInitialDelay();
        Flux<String> scheduledRefreshes = Flux.interval(initialDelay, refreshInterval())
            .map(ignored -> "定时刷新");
        refreshLoop = Flux.merge(scheduledRefreshes, refreshRequests.asFlux())
            .concatMap(this::refreshOnce)
            .subscribe();
    }

    /** 停机步骤：1、停止刷新触发器；2、取消未完成的后台刷新订阅。 */
    @PreDestroy
    public void stopRefreshLoop() {
        stopping = true;
        if (refreshLoop != null && !refreshLoop.isDisposed()) {
            refreshLoop.dispose();
        }
    }

    /** 接收步骤：1、使旧快照失效；2、投递立即刷新信号；
     * 3、由统一刷新链路串行处理。 */
    @EventListener
    public void handleToolsChanged(McpToolsChangedEvent event) {
        mcpToolService.invalidateToolSnapshot();
        refreshRequests.tryEmitNext("MCP 通知，connectionName=" + event.getConnectionName());
    }

    /** 刷新步骤：1、合并并发刷新请求；2、限制后台等待时间；
     * 3、失败时保留旧快照并记录来源。 */
    private Mono<Void> refreshOnce(String trigger) {
        return mcpToolService.refreshToolSnapshot()
            .timeout(properties.getRefreshTimeout())
            .doOnSuccess(snapshot -> log.info("MCP 工具注册表刷新成功，trigger={}，toolCount={}，"
                    + "refreshedAt={}",
                trigger, snapshot.getTools().size(), snapshot.getRefreshedAt()))
            .doOnError(exception -> logRefreshFailure(trigger, exception))
            .onErrorResume(exception -> Mono.empty())
            .then();
    }

    /** 记录步骤：1、停机期间忽略已取消的刷新错误；
     * 2、运行期间记录完整异常用于告警。 */
    private void logRefreshFailure(String trigger, Throwable exception) {
        if (!stopping) {
            log.warn("MCP 工具注册表后台刷新失败，将继续使用旧快照，trigger={}",
                trigger, exception);
        }
    }

    /** 计算步骤：1、读取配置抖动上限；2、为每个实例生成独立的启动预热时间。 */
    private Duration randomInitialDelay() {
        int jitterSeconds = properties.getRefreshJitterSeconds();
        if (jitterSeconds == 0) {
            return Duration.ZERO;
        }
        return Duration.ofMillis(ThreadLocalRandom.current().nextLong(jitterSeconds * 1000L + 1));
    }

    /** 读取步骤：1、读取秒级周期；2、转换为 Reactor 定时器需要的时长。 */
    private Duration refreshInterval() {
        return Duration.ofSeconds(properties.getRefreshIntervalSeconds());
    }
}
