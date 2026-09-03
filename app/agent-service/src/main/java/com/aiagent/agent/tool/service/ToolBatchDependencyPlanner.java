package com.aiagent.agent.tool.service;

import com.aiagent.agent.tool.internal.AgentControlToolProvider;
import com.aiagent.agent.tool.model.ToolCallValidationResult;
import com.aiagent.agent.tool.model.ToolErrorType;

import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 工具批次依赖规划器，在并发提交前为必须跨模型轮次完成的工具建立批次屏障。
 */
@Component
public class ToolBatchDependencyPlanner {

    /** 入口服务定位工具会产生后续实时工具所需的 appId。 */
    public static final String FIND_SERVICE_ENTRY_TOOL_NAME = "findServiceEntry";

    /**
     * 功能：阻止入口定位与依赖定位结果的工具在同一批次并发执行。
     * 执行步骤：1、识别本轮是否包含入口定位；2、保留定位调用和原有拒绝；
     * 3、把其余调用标记为依赖未满足，等待下一轮模型基于 appId 重新规划。
     */
    public List<ToolCallValidationResult> plan(List<ToolCallValidationResult> decisions) {
        List<ToolCallValidationResult> terminalPlanned = planTerminalTool(decisions);
        if (terminalPlanned != null) {
            return terminalPlanned;
        }
        boolean containsServiceEntryLookup = decisions.stream().anyMatch(decision ->
            FIND_SERVICE_ENTRY_TOOL_NAME.equals(decision.toolCall().name()));
        if (!containsServiceEntryLookup) {
            return List.copyOf(decisions);
        }
        return decisions.stream().map(decision -> {
            if (FIND_SERVICE_ENTRY_TOOL_NAME.equals(decision.toolCall().name()) || !decision.isAllowed()) {
                return decision;
            }
            return ToolCallValidationResult.rejected(decision.toolCall(), ToolErrorType.DEPENDENCY_NOT_READY);
        }).toList();
    }

    /**
     * 结束工具必须独占模型轮次，避免一边继续查询一边提交任务终态。
     * 返回空值表示本轮没有结束工具，继续执行普通依赖规划。
     */
    private List<ToolCallValidationResult> planTerminalTool(List<ToolCallValidationResult> decisions) {
        long terminalToolCount = decisions.stream().filter(decision ->
            isTerminalTool(decision.toolCall().name())).count();
        if (terminalToolCount == 0) {
            return null;
        }
        if (terminalToolCount == 1 && decisions.size() == 1) {
            return List.copyOf(decisions);
        }
        return decisions.stream().map(decision -> decision.isAllowed()
            ? ToolCallValidationResult.rejected(decision.toolCall(), ToolErrorType.DEPENDENCY_NOT_READY)
            : decision).toList();
    }

    /** 识别会结束当前任务的内部控制工具。 */
    private boolean isTerminalTool(String toolName) {
        return AgentControlToolProvider.RECORD_FINAL_REASON.equals(toolName)
            || AgentControlToolProvider.SUBMIT_TASK_OUTCOME.equals(toolName);
    }
}
