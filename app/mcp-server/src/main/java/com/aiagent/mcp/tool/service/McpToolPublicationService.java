package com.aiagent.mcp.tool.service;

import com.aiagent.mcp.config.properties.AppProperties.ToolPublicationProperties;
import com.aiagent.mcp.tool.specification.McpToolDefinition;
import com.aiagent.mcp.tool.specification.McpToolDefinitions;

import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * MCP 工具发布服务。
 *
 * <p>配置中心变更只切换发布分组，不修改工具实现；代码可以先上线，
 * 工具列表再按策略切换。</p>
 */
@Service
public class McpToolPublicationService {

    private final McpToolDefinitions definitions;
    private final ObjectProvider<McpStatelessSyncServer> serverProvider;
    private final AtomicReference<Set<String>> exposedGroups;

    public McpToolPublicationService(McpToolDefinitions definitions,
        ObjectProvider<McpStatelessSyncServer> serverProvider, ToolPublicationProperties properties) {
        this.definitions = definitions;
        this.serverProvider = serverProvider;
        this.exposedGroups = new AtomicReference<>(normalizeGroups(properties.getExposedGroups()));
    }

    /** 根据发布分组控制 MCP 对外工具列表，支持工具灰度发布和动态回滚。
     *
     * 启动步骤：1、读取配置中心初始分组；2、筛选工具定义；
     * 3、交给 MCP Server 生成初始 tools/list。
     */
    public List<McpStatelessServerFeatures.SyncToolSpecification> initialSpecifications() {
        Set<String> groups = exposedGroups.get();
        return definitions.getDefinitions().stream()
            .filter(definition -> groups.contains(definition.getPublicationGroup()))
            .map(McpToolDefinition::getSpecification)
            .toList();
    }

    /**
     * 配置刷新步骤：1、计算新旧工具集合；2、更新 MCP Server；3、更新本地发布状态。
     *
     * <p>先更新服务端、成功后再替换本地状态，避免配置状态与实际 tools/list 不一致。</p>
     */
    public synchronized void refresh(Collection<String> newExposedGroups) {
        Set<String> nextGroups = normalizeGroups(newExposedGroups);
        Set<String> currentTools = exposedToolNames(exposedGroups.get());
        Set<String> nextTools = exposedToolNames(nextGroups);
        if (currentTools.equals(nextTools)) {
            exposedGroups.set(nextGroups);
            return;
        }
        McpStatelessSyncServer server = requiredServer();
        updateServer(server, currentTools, nextTools);
        exposedGroups.set(nextGroups);
    }

    /** 校验步骤：1、查找工具定义；2、确认分组已发布；3、未发布时拒绝调用。 */
    public void ensureExposed(String toolName) {
        McpToolDefinition definition = definitions.getRequired(toolName);
        if (!exposedGroups.get().contains(definition.getPublicationGroup())) {
            throw new IllegalStateException("MCP 工具当前未发布: " + toolName);
        }
    }

    public Set<String> currentExposedGroups() {
        return exposedGroups.get();
    }

    private Set<String> exposedToolNames(Set<String> groups) {
        return definitions.getDefinitions().stream()
            .filter(definition -> groups.contains(definition.getPublicationGroup()))
            .map(McpToolDefinition::getToolName)
            .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
    }

    private void updateServer(McpStatelessSyncServer server, Set<String> currentTools, Set<String> nextTools) {
        Set<String> addedTools = new LinkedHashSet<>();
        Set<String> removedTools = new LinkedHashSet<>();
        try {
            addNewTools(server, currentTools, nextTools, addedTools);
            removeOldTools(server, currentTools, nextTools, removedTools);
        } catch (RuntimeException exception) {
            rollbackServer(server, addedTools, removedTools, exception);
            throw exception;
        }
    }

    /**
     * 先增加新工具再删除旧工具，失败时回滚已完成的局部变更，
     * 避免工具列表停在半切换状态。
     */
    private void addNewTools(McpStatelessSyncServer server, Set<String> currentTools,
        Set<String> nextTools, Set<String> addedTools) {
        definitions.getDefinitions().stream()
            .filter(definition -> nextTools.contains(definition.getToolName())
                && !currentTools.contains(definition.getToolName()))
            .forEach(definition -> {
                server.addTool(definition.getSpecification());
                addedTools.add(definition.getToolName());
            });
    }

    private void removeOldTools(McpStatelessSyncServer server, Set<String> currentTools,
        Set<String> nextTools, Set<String> removedTools) {
        currentTools.stream()
            .filter(toolName -> !nextTools.contains(toolName))
            .forEach(toolName -> {
                server.removeTool(toolName);
                removedTools.add(toolName);
            });
    }

    private void rollbackServer(McpStatelessSyncServer server, Set<String> addedTools,
        Set<String> removedTools, RuntimeException originalException) {
        try {
            addedTools.forEach(server::removeTool);
            removedTools.forEach(toolName -> server.addTool(definitions.getRequired(toolName).getSpecification()));
        } catch (RuntimeException rollbackException) {
            originalException.addSuppressed(rollbackException);
        }
    }

    private McpStatelessSyncServer requiredServer() {
        McpStatelessSyncServer server = serverProvider.getIfAvailable();
        if (server == null) {
            throw new IllegalStateException("MCP Server 尚未完成初始化，暂不能刷新工具发布策略");
        }
        return server;
    }

    private Set<String> normalizeGroups(Collection<String> groups) {
        if (groups == null) {
            throw new IllegalArgumentException("工具发布分组不能为空");
        }
        Set<String> normalized = new LinkedHashSet<>();
        groups.forEach(group -> {
            if (group == null || group.isBlank()) {
                throw new IllegalArgumentException("工具发布分组不能包含空值");
            }
            normalized.add(group.trim());
        });
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("工具发布分组不能为空");
        }
        return Set.copyOf(normalized);
    }
}
