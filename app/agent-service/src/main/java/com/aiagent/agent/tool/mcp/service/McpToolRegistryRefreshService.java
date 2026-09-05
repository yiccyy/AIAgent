package com.aiagent.agent.tool.mcp.service;

import com.aiagent.agent.config.properties.AppProperties.McpToolRegistryProperties;
import com.aiagent.agent.tool.mcp.model.McpToolRegistrySnapshot;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.mcp.McpToolsChangedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** 负责定时刷新 MCP 工具列表，刷新失败时保留最近一次成功快照。 */
@Slf4j
@RequiredArgsConstructor
@Component
public class McpToolRegistryRefreshService {

    private final McpToolService mcpToolService;
    private final McpToolRegistryProperties properties;
    private final ScheduledExecutorService refreshExecutor = Executors.newSingleThreadScheduledExecutor(
        runnable -> new Thread(runnable, "mcp-tool-registry-refresh"));
    private volatile boolean stopping;

    /** 启动步骤：1、计算多实例随机预热延迟；2、按固定周期提交刷新任务。 */
    @PostConstruct
    public void startRefreshLoop() {
        Duration initialDelay = randomInitialDelay();
        refreshExecutor.scheduleAtFixedRate(() -> refreshOnce("定时刷新"), initialDelay.toMillis(),
            refreshInterval().toMillis(), TimeUnit.MILLISECONDS);
    }

    /** 停机步骤：1、停止接收刷新任务；2、取消等待中的刷新；3、释放线程。 */
    @PreDestroy
    public void stopRefreshLoop() {
        stopping = true;
        refreshExecutor.shutdownNow();
    }

    /** 收到工具变化通知后立即失效旧快照，并提交一次刷新。 */
    @EventListener
    public void handleToolsChanged(McpToolsChangedEvent event) {
        mcpToolService.invalidateToolSnapshot();
        refreshExecutor.execute(() -> refreshOnce("MCP 通知，connectionName=" + event.getConnectionName()));
    }

    /** 刷新工具列表；失败时只记录日志，不清空上一份可用快照。 */
    private void refreshOnce(String trigger) {
        if (stopping) {
            return;
        }
        try {
            McpToolRegistrySnapshot snapshot = mcpToolService.refreshToolSnapshot();
            log.info("MCP 工具注册表刷新成功，trigger={}，toolCount={}，refreshedAt={}", trigger,
                snapshot.getTools().size(), snapshot.getRefreshedAt());
        } catch (RuntimeException exception) {
            log.warn("MCP 工具注册表后台刷新失败，将继续使用旧快照，trigger={}",
                trigger, exception);
        }
    }

    /** 计算启动随机延迟，减少多实例同时请求 MCP 服务。 */
    private Duration randomInitialDelay() {
        int jitterSeconds = properties.getRefreshJitterSeconds();
        if (jitterSeconds == 0) {
            return Duration.ZERO;
        }
        return Duration.ofMillis(ThreadLocalRandom.current().nextLong(jitterSeconds * 1000L + 1));
    }

    /** 读取秒级刷新周期。 */
    private Duration refreshInterval() {
        return Duration.ofSeconds(properties.getRefreshIntervalSeconds());
    }
}
