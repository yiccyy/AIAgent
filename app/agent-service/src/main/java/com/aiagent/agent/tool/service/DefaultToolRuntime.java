package com.aiagent.agent.tool.service;

import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.permission.ToolPermissionService;
import com.aiagent.agent.tool.internal.AgentControlToolProvider;
import com.aiagent.agent.tool.internal.InternalToolCatalog;
import com.aiagent.agent.tool.internal.ToolResultSnapshotToolProvider;
import com.aiagent.agent.tool.mcp.service.McpToolService;
import com.aiagent.agent.tool.mcp.service.McpToolCatalog;
import com.aiagent.agent.tool.api.ToolRuntime;
import com.aiagent.agent.tool.model.PreparedToolExecution;
import com.aiagent.agent.tool.model.ToolCallValidationResult;
import com.aiagent.agent.tool.model.ToolDefinition;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 应用默认工具运行时。
 *
 * <p>这里负责静态组合 MCP 工具目录和内部工具目录，不提供热插拔能力；应用启动后的
 * 工具边界由当前配置和远端 MCP 快照决定，符合单一业务应用的使用场景。</p>
 */
@Component
@RequiredArgsConstructor
public class DefaultToolRuntime implements ToolRuntime {

    private final McpToolService mcpToolService;
    private final AgentControlToolProvider internalToolProvider;
    private final ToolResultSnapshotToolProvider snapshotToolProvider;
    private final McpToolCatalog mcpToolCatalog;
    private final InternalToolCatalog internalToolCatalog;
    private final ToolPermissionService permissionService;

    @Override
    public List<ToolDefinition> listExternalTools() {
        return mcpToolCatalog.listAvailableTools();
    }

    @Override
    public List<ToolDefinition> listInternalTools() {
        return internalToolCatalog.listAvailableTools();
    }

    @Override
    public List<ToolDefinition> listSnapshotReadTools() {
        return snapshotToolProvider.getTools();
    }

    @Override
    public List<ToolDefinition> listTerminalTools() {
        return internalToolCatalog.listTerminalTools();
    }

    /** 1、区分内部控制工具；2、校验外部参数；3、串行检查服务权限；4、恢复原始调用顺序。 */
    @Override
    public List<PreparedToolExecution> prepareExecutions(UserRequestContext user,
        List<ToolCallValidationResult> decisions) {
        List<ToolCallValidationResult> externalDecisions = new ArrayList<>();
        List<PreparedToolExecution> prepared = new ArrayList<>();
        for (ToolCallValidationResult decision : decisions) {
            if (isInternalTool(decision.toolCall().name())) {
                prepared.add(prepareInternal(decision));
            } else {
                externalDecisions.add(decision);
            }
        }
        if (!externalDecisions.isEmpty()) {
            prepared.addAll(permissionService.authorize(user, mcpToolService.prepareExecutions(externalDecisions)));
        }
        return reorder(decisions, prepared);
    }

    @Override
    public ToolExecutionResult execute(String taskId, String executorId, long executionVersion, int modelRound,
        PreparedToolExecution execution) {
        if (isInternalTool(execution.toolCall().name())) {
            if (snapshotToolProvider.isInternalTool(execution.toolCall().name())) {
                return snapshotToolProvider.runTool(taskId, execution);
            }
            return internalToolProvider.runTool(taskId, executorId, executionVersion, modelRound, execution);
        }
        return mcpToolService.executeTool(taskId, execution);
    }

    @Override
    public boolean isInternalTool(String toolName) {
        return internalToolProvider.isInternalTool(toolName) || snapshotToolProvider.isInternalTool(toolName);
    }

    /** 创建内部工具计划，使其与外部工具共享生命周期和批次执行模型。 */
    private PreparedToolExecution prepareInternal(ToolCallValidationResult decision) {
        if (!decision.isAllowed()) {
            return PreparedToolExecution.rejected(decision.toolCall(), decision.rejectionType());
        }
        return PreparedToolExecution.internal(decision.toolCall(), decision.toolCall().arguments());
    }

    /** 按模型原始调用顺序恢复计划，保证并发执行完成顺序不影响结果回填。 */
    private List<PreparedToolExecution> reorder(List<ToolCallValidationResult> decisions,
        List<PreparedToolExecution> prepared) {
        List<PreparedToolExecution> remaining = new ArrayList<>(prepared);
        List<PreparedToolExecution> ordered = new ArrayList<>();
        for (ToolCallValidationResult decision : decisions) {
            for (int index = 0; index < remaining.size(); index++) {
                PreparedToolExecution execution = remaining.get(index);
                if (execution.toolCall().id().equals(decision.toolCall().id())) {
                    ordered.add(execution);
                    remaining.remove(index);
                    break;
                }
            }
        }
        return List.copyOf(ordered);
    }
}
