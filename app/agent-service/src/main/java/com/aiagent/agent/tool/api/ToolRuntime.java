package com.aiagent.agent.tool.api;

import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.tool.model.PreparedToolExecution;
import com.aiagent.agent.tool.model.ToolCallValidationResult;
import com.aiagent.agent.tool.model.ToolDefinition;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import java.util.List;

/**
 * Agent 工具运行时边界，统一工具目录、前置校验、执行分派和结果返回。
 *
 * <p>Agent 主循环只依赖此边界，不关心工具来自 MCP 还是应用内部，从而把工具实现变化
 * 限制在运行时和具体适配器内。</p>
 */
public interface ToolRuntime {

    String RECORD_FINAL_REASON = "recordFinalReason";
    String SUBMIT_TASK_OUTCOME = "submitTaskOutcome";

    /** 返回当前应用允许模型使用的外部工具定义。 */
    List<ToolDefinition> listExternalTools();

    /** 返回问题排查模式需要的内部控制工具定义。 */
    List<ToolDefinition> listInternalTools();

    /** 返回知识答疑和问题排查都可使用的快照回读工具定义。 */
    default List<ToolDefinition> listSnapshotReadTools() {
        return List.of();
    }

    /** 返回工具额度耗尽后仍允许调用的结束工具定义。 */
    List<ToolDefinition> listTerminalTools();

    /** 根据可信用户、参数校验和服务权限检查冻结本轮工具执行计划。 */
    List<PreparedToolExecution> prepareExecutions(UserRequestContext user, List<ToolCallValidationResult> decisions);

    /** 执行已冻结的工具计划，并统一返回成功、失败、拒绝或未知终态。 */
    ToolExecutionResult execute(String taskId, String executorId, long executionVersion, int modelRound,
        PreparedToolExecution execution);

    /** 判断工具是否属于应用内部控制工具。 */
    boolean isInternalTool(String toolName);
}
