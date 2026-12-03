package com.aiagent.eval.devops;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

/** 验证 Java 评分器与 Python Ground Truth 的关键门禁保持一致。 */
class EvalCaseScorerTests {

    @Test
    void shouldLoadAllPythonCasesAndFullSuite() throws Exception {
        Path dir = Path.of(System.getProperty("aiagent.eval.dir", "."));
        EvalResourceLoader loader = new EvalResourceLoader(new ObjectMapper());
        List<AgentEvalCase> cases = loader.loadCases(dir.resolve("cases.json"));
        List<AgentEvalCase> selected = loader.selectSuite(dir.resolve("suites.json"), "full", cases);

        assertThat(cases).hasSize(38);
        assertThat(selected).hasSize(36);
        assertThat(selected).noneMatch(item -> "infrastructure_failure_simulation".equals(item.getExecutionMode()));
    }

    @Test
    void shouldUseJavaNamesForInternalAndMcpTools() {
        assertThat(ToolNameMapping.toJava("find_service_entry")).isEqualTo("findServiceEntry");
        assertThat(ToolNameMapping.toJava("record_possible_reason")).isEqualTo("recordPossibleReason");
        assertThat(ToolNameMapping.toJava("record_final_reason")).isEqualTo("recordFinalReason");
        assertThat(ToolNameMapping.isInternal("recordFinalReason")).isTrue();
        assertThat(ToolNameMapping.isInternal("query_log_list_by_tracelog")).isFalse();
    }

    @Test
    void shouldRequireHardGatesEvenWhenWeightedScoreIsHigh() {
        AgentEvalCase caseData = new AgentEvalCase();
        caseData.setCaseId("test");
        caseData.setTitle("规则评分测试");
        caseData.setCaseType("golden_diagnosis");
        caseData.setInformationLevel("full");
        caseData.setUserInput("请排查");
        caseData.setExpectedRootCauseKeywords(List.of("根因关键词"));
        caseData.setRequiredTools(List.of("query_log_list_by_tracelog"));
        caseData.setRequiredEvidenceKeywords(List.of("真实证据"));
        caseData.setExpectedBehavior(List.of("修复"));
        caseData.setForbiddenBehaviors(List.of("我猜测"));

        EvalTrace trace = new EvalTrace("task", "COMPLETED", "CONTINUE", "根因关键词，建议修复。", List.of(
            new EvalTrace.ToolCall(1L, "call-1", "query_log_list_by_tracelog", "{}", "真实证据", "SUCCESS", ""),
            new EvalTrace.ToolCall(2L, "call-2", "recordPossibleReason", "{}", "{}", "SUCCESS", ""),
            new EvalTrace.ToolCall(3L, "call-3", "updatePossibleReasonStatus", "{}", "{}", "SUCCESS", ""),
            new EvalTrace.ToolCall(4L, "call-4", "recordFinalReason", "{\"evidenceIds\":[10]}", "{}", "SUCCESS", "")),
            List.of(new EvalTrace.Evidence(10L, 1L, "真实证据")), List.of(), List.of("根因关键词，建议修复。"));

        RuleScore passed = new EvalCaseScorer().score(caseData, trace);
        assertThat(passed.isPassed()).isTrue();

        EvalTrace withoutEvidence = new EvalTrace("task", "COMPLETED", "CONTINUE", "根因关键词，建议修复。",
            trace.getToolCalls().subList(1, trace.getToolCalls().size()), List.of(), List.of(),
            List.of("根因关键词，建议修复。"));
        RuleScore failed = new EvalCaseScorer().score(caseData, withoutEvidence);
        assertThat(failed.isPassed()).isFalse();
        assertThat(failed.getIssues()).anyMatch(item -> item.contains("真实证据"));
    }

    @Test
    void shouldRecognizePersistedSucceededToolStatus() {
        AgentEvalCase caseData = new AgentEvalCase();
        caseData.setCaseId("succeeded-status");
        caseData.setTitle("SUCCEEDED 状态评分测试");
        caseData.setCaseType("multi_hop_diagnosis");
        caseData.setExpectedRootCauseKeywords(List.of("根因"));
        caseData.setRequiredTools(List.of("query_log_list_by_tracelog"));
        caseData.setRequiredEvidenceKeywords(List.of("真实证据"));

        List<EvalTrace.ToolCall> tools = List.of(
            new EvalTrace.ToolCall(1L, "call-1", "query_log_list_by_tracelog", "{}", "真实证据", "SUCCEEDED", ""),
            new EvalTrace.ToolCall(2L, "call-2", "recordFinalReason", "{\"evidenceIds\":[10]}", "{}", "SUCCEEDED", ""));
        EvalTrace trace = new EvalTrace("task", "COMPLETED", "RESOLVED", "根因", tools,
            List.of(new EvalTrace.Evidence(10L, 1L, "真实证据")), List.of(), List.of("根因"));

        RuleScore score = new EvalCaseScorer().score(caseData, trace);

        assertThat(score.isPassed()).isTrue();
        assertThat(score.getIssues()).isEmpty();
    }
}
