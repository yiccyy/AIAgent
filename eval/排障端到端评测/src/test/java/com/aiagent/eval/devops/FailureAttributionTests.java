package com.aiagent.eval.devops;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

/** 验证报告归因只使用执行状态和规则事实，不依赖模型 Judge。 */
class FailureAttributionTests {

    @Test
    void shouldUseFirstFailedRuleAsFirstDeviation() {
        AgentEvalCase caseData = new AgentEvalCase();
        caseData.setCaseId("case-1");
        RuleScore score = new RuleScore(0.5, false, List.of(
            new RuleCheck("required_tools", false, "缺少工具", "tool_selection_failed"),
            new RuleCheck("root_cause_keywords", false, "缺少根因", "root_cause_missing")),
            List.of("缺少工具"), List.of("tool_selection_failed"));
        AgentEvalRunner.CaseResult result = AgentEvalRunner.CaseResult.completed(caseData,
            new EvalTrace("task", "COMPLETED", "CONTINUE", "", List.of(), List.of(), List.of(), List.of()),
            score, JudgeResult.skipped());

        assertThat(result.getAttribution().getFirstDeviation()).startsWith("required_tools：");
        assertThat(result.getAttribution().getConclusionStatus()).isEqualTo("已确认");
        assertThat(result.getAttribution().getOwnership()).isEqualTo("智能体能力表现");
        assertThat(new ObjectMapper().writeValueAsString(Map.of("results", List.of(result))))
            .contains("attribution");
    }

    @Test
    void shouldKeepInfrastructureFailureOutOfCapabilityAttribution() {
        AgentEvalCase caseData = new AgentEvalCase();
        caseData.setCaseId("case-2");
        AgentEvalRunner.CaseResult result = AgentEvalRunner.CaseResult.infrastructure(caseData, "模型额度不足");

        assertThat(result.isPassed()).isFalse();
        assertThat(result.getAttribution().getProblemType()).isEqualTo("基础设施执行失败");
        assertThat(result.processStatus()).isEqualTo("等待依赖恢复");
    }
}
