package com.aiagent.agent.task.service;

import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.tool.model.ToolExecutionResult;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * 生成任务失败时面向用户的固定三段式回答。
 *
 * <p>失败回答只读取 Harness 已记录的执行结果，不读取模型未提交的自由文本，
 * 防止模型在协议失败后又通过失败摘要补写未经校验的结论。</p>
 */
@Service
public class TaskFailureAnswerService {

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
            + "\n\n" + section("建议与下一步", renderNextStep());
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
            + "已登记证据：" + evidenceIds.size() + " 条。";
    }

    /** 给协议失败提供明确动作，不要求用户补充与本次失败无关的业务信息。 */
    private String renderNextStep() {
        return "未完成步骤：提交任务结果并生成最终回答。\n\n"
            + "本次失败属于排障智能体执行协议失败，不是用户排查信息不足。\n\n"
            + "建议重新发起排查；如果重复出现此问题，建议转人工处理。";
    }

    /** 统一三段式标题，保证失败回答与正常回答使用同一展示结构。 */
    private String section(String title, String content) {
        return "### " + title + "\n\n" + content;
    }
}
