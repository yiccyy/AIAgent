package com.aiagent.agent.task.service;

import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.model.ToolErrorType;
import com.aiagent.agent.task.enums.TaskOutcome;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * 生成任务协议失败或 Harness 安全收口时面向用户的固定三段式回答。
 *
 * <p>失败回答只读取 Harness 已记录的执行结果，不读取模型未提交的自由文本，
 * 防止模型在协议失败后又通过失败摘要补写未经校验的结论。</p>
 */
@Service
public class TaskFailureAnswerService {

    /**
     * 生成无法确认根因时的正常完成回答。
     *
     * <p>执行步骤：1、读取已完成工具调用；2、保留已登记证据摘要；
     * 3、明确说明没有形成可信根因；4、按权限拒绝、校验故障或普通证据缺口给出下一步。</p>
     */
    public String renderUnableToConfirm(AgentExecutionContext context, String reason) {
        List<ToolExecutionResult> executions = context == null
            ? List.of() : context.getToolExecutions();
        String conclusion = "本次排查已结束，现有证据不足以确认根因。\n\n"
            + "收口原因：" + reason + "。";
        return section("排查结论", conclusion)
            + "\n\n" + section("核验依据", renderEvidence(executions))
            + "\n\n" + section("建议与下一步", renderUnableToConfirmNextStep(executions));
    }

    /** 知识答疑预算耗尽时只陈述资料限制，不把它误写成问题排查结论。 */
    public String renderKnowledgeBudgetReached(AgentExecutionContext context, String reason) {
        List<ToolExecutionResult> executions = context == null
            ? List.of() : context.getToolExecutions();
        String description = "本次知识检索已结束。" + reason
            + "，当前只能基于已取得资料回答。";
        return section("答复说明", description)
            + "\n\n" + section("已取得资料", renderEvidence(executions))
            + "\n\n" + section("建议", permissionNextStep(executions).isBlank()
                ? "如需更完整的回答，请缩小问题范围，或补充相关资料。"
                : permissionNextStep(executions));
    }

    /** 按已接受的任务结果生成安全回答，避免推翻已通过的业务结论。 */
    public String renderAcceptedOutcomeFallback(AgentExecutionContext context, String reason) {
        TaskOutcome outcome = context.getTaskOutcome();
        if (outcome == TaskOutcome.RESOLVED) {
            return section("排查结论", "最终原因已经通过证据门禁确认，"
                + "但系统未能完成回答整理。")
                + "\n\n" + section("核验依据", renderEvidence(context.getToolExecutions()))
                + "\n\n" + section("建议与下一步", "系统保留了已确认原因和排查证据，"
                + "请查看本任务的排查记录。");
        }
        if (outcome == TaskOutcome.NEED_USER_CONFIRMATION) {
            return section("排查结论", "本次排查需要补充信息后继续。" + reason + "。")
                + "\n\n" + section("核验依据", renderEvidence(context.getToolExecutions()))
                + "\n\n" + section("建议与下一步", "请按任务中记录的问题补充信息，"
                + "然后继续排查。");
        }
        if (outcome == TaskOutcome.CONTINUE) {
            return section("排查结论", "本次排查暂未结束，"
                + "现有结果可以在当前问题中继续核验。")
                + "\n\n" + section("核验依据", renderEvidence(context.getToolExecutions()))
                + "\n\n" + section("建议与下一步", "请在当前问题中继续排查，"
                + "系统会保留已有记录。");
        }
        return renderUnableToConfirm(context, reason);
    }

    /**
     * 生成模型结果协议重试耗尽时的回答。
     *
     * <p>执行步骤：1、读取已完成工具调用；2、统计明确结果和证据数量；
     * 3、按固定三段式生成失败回答。</p>
     */
    public String renderModelProtocolFailure(AgentExecutionContext context) {
        List<ToolExecutionResult> executions = context == null
            ? List.of() : context.getToolExecutions();
        return section("排查结论", renderConclusion())
            + "\n\n" + section("核验依据", renderEvidence(executions))
            + "\n\n" + section("建议与下一步", renderNextStep() + permissionNextStep(executions));
    }

    /** 为取消或未分类失败任务生成可持久化的说明，避免历史记录只剩耗时没有正文。 */
    public String renderTaskStopped(AgentExecutionContext context, String reason) {
        List<ToolExecutionResult> executions = context == null
            ? List.of() : context.getToolExecutions();
        String stopReason = reason == null || reason.isBlank() ? "任务未能完成" : reason;
        return section("任务状态", "本次任务未完成，未形成完整回答。\n\n停止原因：" + stopReason + "。")
            + "\n\n" + section("已保留内容", renderEvidence(executions))
            + "\n\n" + section("建议", "请重新发起任务；如果问题重复出现，请检查服务状态或转人工处理。");
    }

    /** 说明任务没有形成可信根因，避免把协议失败误读成业务结论。 */
    private String renderConclusion() {
        return "本次排查未完成，未形成经过校验的可信根因。\n\n"
            + "失败原因：排障智能体在重试后仍未按任务结果协议提交结果，"
            + "系统已终止本次任务。";
    }

    /** 根据已持久化工具结果生成核验摘要，不声称模型尚未提交的内容为事实。 */
    private String renderEvidence(List<ToolExecutionResult> executions) {
        if (executions.isEmpty()) {
            return "已完成步骤：已启动问题现象分析，但尚未执行排查工具。\n\n"
                + "已确认事实：本次没有形成通过 Harness 校验的事实或根因断言。\n\n"
                + "已登记证据：0 条。";
        }
        int successfulExecutions = 0;
        Set<Long> evidenceIds = new LinkedHashSet<>();
        Set<String> toolNames = new LinkedHashSet<>();
        for (ToolExecutionResult execution : executions) {
            toolNames.add(ToolDisplayResolver.displayName(execution.getToolName()));
            if (execution.isSuccess()) {
                successfulExecutions++;
            }
            evidenceIds.addAll(execution.getEvidenceIds());
        }
        return "已完成步骤：已处理 " + executions.size() + " 次排查工具调用（其中 "
            + successfulExecutions + " 次得到明确结果）。\n"
            + "涉及操作：" + String.join("、", toolNames) + "。\n\n"
            + "已确认事实：本次没有形成通过 Harness 校验的事实或根因断言。\n\n"
            + "已登记证据：" + evidenceIds.size() + " 条。" + renderPermissionLimits(executions);
    }

    /** 给协议失败提供明确动作，不要求用户补充与本次失败无关的业务信息。 */
    private String renderNextStep() {
        return "未完成步骤：提交任务结果并生成最终回答。\n\n"
            + "本次失败属于排障智能体执行协议失败，不是用户排查信息不足。\n\n"
            + "建议重新发起排查；如果重复出现此问题，建议转人工处理。";
    }

    /** 协议纠错或预算耗尽后建议沿用现有问题继续补充信息，避免丢失已完成排查。 */
    private String renderUnableToConfirmNextStep(List<ToolExecutionResult> executions) {
        String permissionAdvice = permissionNextStep(executions);
        if (!permissionAdvice.isBlank()) {
            return "系统已保留已经取得的工具结果和证据，现有证据不足以确认根因。"
                + permissionAdvice;
        }
        return "系统已保留本次工具结果和证据，但没有形成通过门禁的最终原因。\n\n"
            + "建议补充更明确的时间范围、服务信息或异常样本，"
            + "然后在当前问题中继续排查。";
    }

    /** 仅从真实拒绝结果提取缺失查询来源，不将权限失败登记为业务异常证据。 */
    private String renderPermissionLimits(List<ToolExecutionResult> executions) {
        Set<String> denied = permissionOperations(executions, ToolErrorType.PERMISSION_DENIED);
        Set<String> unavailable = permissionOperations(executions, ToolErrorType.PERMISSION_CHECK_UNAVAILABLE);
        String limits = "";
        if (!denied.isEmpty()) {
            limits += "\n\n未取得的查询结果：" + String.join("、", denied) + "因无权限未执行。";
        }
        if (!unavailable.isEmpty()) {
            limits += "\n\n暂无法完成的查询：" + String.join("、", unavailable) + "因权限校验暂不可用未执行。";
        }
        return limits.isEmpty() ? "" : limits + "\n这些查询未执行，不能据此认定服务正常、没有异常或确认故障原因。";
    }

    /** 将不同权限状态对应到可执行动作，避免把系统故障误导成申请权限或补充无关参数。 */
    private String permissionNextStep(List<ToolExecutionResult> executions) {
        String advice = "";
        if (!permissionOperations(executions, ToolErrorType.PERMISSION_DENIED).isEmpty()) {
            advice += "\n\n请申请或确认相关服务的查询权限，生效后在当前问题中继续排查；"
                + "也可以补充上述缺失的日志、监控或其他查询证据。";
        }
        if (!permissionOperations(executions, ToolErrorType.PERMISSION_CHECK_UNAVAILABLE).isEmpty()) {
            advice += "\n\n权限校验恢复后可在当前问题中重试受影响的查询；"
                + "暂时无法校验不代表你没有权限。";
        }
        return advice;
    }

    /** 用固定展示名称汇总操作，不展示工具参数、原始异常或内部接口信息。 */
    private Set<String> permissionOperations(List<ToolExecutionResult> executions, ToolErrorType type) {
        Set<String> operations = new LinkedHashSet<>();
        executions.stream().filter(execution -> execution.getErrorType() == type)
            .forEach(execution -> operations.add(ToolDisplayResolver.displayName(execution.getToolName())));
        return operations;
    }

    /** 统一三段式标题，保证失败回答与正常回答使用同一展示结构。 */
    private String section(String title, String content) {
        return "### " + title + "\n\n" + content;
    }
}
