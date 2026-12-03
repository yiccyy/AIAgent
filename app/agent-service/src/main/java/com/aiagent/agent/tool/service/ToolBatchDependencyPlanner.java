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
    /** 发布记录会产生代码搜索所需的 commitId。 */
    public static final String QUERY_RELEASE_HISTORY_TOOL_NAME = "query_service_release_history";
    /** 代码搜索会产生文件读取所需的仓库内路径。 */
    public static final String SEARCH_CODE_TOOL_NAME = "search_code";
    public static final String READ_CODE_FILE_TOOL_NAME = "read_code_file";

    /**
     * 功能：阻止存在数据依赖的工具在同一批次并发执行。
     * 执行步骤：1、处理结束工具独占约束；2、识别入口、发布和代码搜索依赖；
     * 3、只执行当前批次可以产生前置数据的工具，其余工具等待下一轮重新规划。
     */
    public List<ToolCallValidationResult> plan(List<ToolCallValidationResult> decisions) {
        List<ToolCallValidationResult> terminalPlanned = planTerminalTool(decisions);
        if (terminalPlanned != null) {
            return terminalPlanned;
        }
        String blockingTool = findBlockingTool(decisions);
        if (blockingTool == null) {
            return List.copyOf(decisions);
        }
        return decisions.stream().map(decision -> {
            if (blockingTool.equals(decision.toolCall().name()) || !decision.isAllowed()) {
                return decision;
            }
            return ToolCallValidationResult.rejected(decision.toolCall(), ToolErrorType.DEPENDENCY_NOT_READY);
        }).toList();
    }

    /** 按最早的数据生产步骤选择当前批次唯一可以执行的依赖工具。 */
    private String findBlockingTool(List<ToolCallValidationResult> decisions) {
        if (contains(decisions, FIND_SERVICE_ENTRY_TOOL_NAME)) {
            return FIND_SERVICE_ENTRY_TOOL_NAME;
        }
        if (contains(decisions, QUERY_RELEASE_HISTORY_TOOL_NAME)
            && (contains(decisions, SEARCH_CODE_TOOL_NAME) || contains(decisions, READ_CODE_FILE_TOOL_NAME))) {
            return QUERY_RELEASE_HISTORY_TOOL_NAME;
        }
        if (contains(decisions, SEARCH_CODE_TOOL_NAME) && contains(decisions, READ_CODE_FILE_TOOL_NAME)) {
            return SEARCH_CODE_TOOL_NAME;
        }
        return null;
    }

    private boolean contains(List<ToolCallValidationResult> decisions, String toolName) {
        return decisions.stream().anyMatch(decision -> toolName.equals(decision.toolCall().name()));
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
