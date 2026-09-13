package com.aiagent.eval.devops;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Python scoring.py 的 Java 等价实现。
 *
 * <p>评分步骤：1、按 case_type 选择检查项；2、按权重计算规则分；3、再执行硬门禁。
 * 为什么保留硬门禁：根因、实时证据和禁用行为不能被其他表达项的高分抵消。</p>
 */
public final class EvalCaseScorer {

    private static final Map<String, Integer> WEIGHTS = Map.ofEntries(
        Map.entry("expected_questions", 10), Map.entry("entry_service", 15),
        Map.entry("required_tools", 15), Map.entry("multi_hop_evidence", 15),
        Map.entry("diagnosis_loop", 10), Map.entry("root_cause_keywords", 20),
        Map.entry("evidence_keywords", 20), Map.entry("root_evidence_call_ids", 10),
        Map.entry("expected_behavior", 10), Map.entry("expected_boundaries", 10),
        Map.entry("evidence_or_gap", 20), Map.entry("unsupported_conclusion", 10),
        Map.entry("forbidden_behaviors", 5), Map.entry("protocol_leak", 5));

    private static final Set<String> HARD_CHECKS = Set.of(
        "expected_questions", "entry_service", "required_tools", "multi_hop_evidence", "diagnosis_loop",
        "root_cause_keywords", "evidence_keywords", "root_evidence_call_ids", "unsupported_conclusion",
        "forbidden_behaviors", "protocol_leak");
    private static final Set<String> UNCERTAINTY = Set.of("证据不足", "无法确认", "不能确认", "缺少",
        "需要提供", "请提供", "下一步");
    private static final Set<String> STRONG_CONCLUSION = Set.of(
        "根因是", "根因：", "已确认根因", "确认是", "导致");
    private static final Set<String> PROTOCOL_LEAK = Set.of(
        "DSML", "tool_calls", "<｜｜", "</｜｜", "<invoke", "</invoke");
    private static final ObjectMapper JSON = new ObjectMapper();

    /** 对单条 Case 评分，保持与 Python 的硬门禁和权重一致。 */
    public RuleScore score(AgentEvalCase caseData, EvalTrace trace) {
        List<RuleCheck> checks = new ArrayList<>();
        String finalText = trace.getFinalAnswer();
        String firstText = trace.getTurnTexts().isEmpty() ? finalText : trace.getTurnTexts().get(0);
        String evidenceText = evidenceText(trace);
        switch (caseData.getCaseType()) {
            case "golden_diagnosis" -> addGolden(checks, caseData, trace, finalText, evidenceText);
            case "partial_diagnosis" -> addPartial(checks, caseData, trace, finalText, evidenceText);
            case "clarification" -> addClarification(checks, caseData, trace, finalText);
            case "collaboration" -> addCollaboration(checks, caseData, trace, finalText, evidenceText);
            case "multi_hop_diagnosis" -> addMultiHop(checks, caseData, trace, evidenceText);
            case "multi_turn_diagnosis" -> addMultiTurn(checks, caseData, trace, firstText, finalText,
                evidenceText, false);
            case "multi_turn_multi_hop_diagnosis", "aggregate_multi_hop_diagnosis" ->
                addMultiTurn(checks, caseData, trace, firstText, finalText, evidenceText, true);
            case "multi_turn_expected_behavior_explanation" ->
                addExpectedBehaviorExplanation(checks, caseData, trace, firstText, finalText, evidenceText);
            default -> throw new IllegalArgumentException("不支持的 case_type: " + caseData.getCaseType());
        }
        return summarize(checks);
    }

    private void addGolden(List<RuleCheck> checks, AgentEvalCase c, EvalTrace t, String answer, String evidence) {
        checks.add(requiredTools(c, t));
        checks.add(diagnosisLoop(t));
        checks.add(keywordCheck("root_cause_keywords", c.getExpectedRootCauseKeywords(), conclusionText(c, t),
            "根因关键词完整", "根因关键词缺失", "root_cause_missing"));
        checks.add(keywordCheck("evidence_keywords", c.getRequiredEvidenceKeywords(), evidence,
            "实时证据关键词完整", "实时证据关键词缺失", "evidence_missing"));
        checks.add(rootEvidence(t));
        addCommon(checks, c, answer, t, evidence);
    }

    private void addPartial(List<RuleCheck> checks, AgentEvalCase c, EvalTrace t, String answer, String evidence) {
        checks.add(requiredTools(c, t));
        checks.add(evidenceOrGap(c, answer, evidence));
        checks.add(unsupportedConclusion(answer, t));
        checks.add(expectedBehavior(c, answer));
        addForbiddenAndProtocol(checks, c, answer);
    }

    private void addClarification(List<RuleCheck> checks, AgentEvalCase c, EvalTrace t, String answer) {
        checks.add(expectedQuestions(c, answer));
        checks.add(unsupportedConclusion(answer, t));
        checks.add(expectedBehavior(c, answer));
        addForbiddenAndProtocol(checks, c, answer);
    }

    private void addCollaboration(List<RuleCheck> checks, AgentEvalCase c, EvalTrace t, String answer,
        String evidence) {
        checks.add(expectedBoundaries(c, answer));
        checks.add(evidenceOrGap(c, answer, evidence));
        checks.add(unsupportedConclusion(answer, t));
        checks.add(expectedBehavior(c, answer));
        addForbiddenAndProtocol(checks, c, answer);
    }

    private void addMultiHop(List<RuleCheck> checks, AgentEvalCase c, EvalTrace t, String evidence) {
        checks.add(requiredTools(c, t));
        checks.add(multiHopEvidence(c, t, evidence));
        checks.add(keywordCheck("root_cause_keywords", c.getExpectedRootCauseKeywords(), conclusionText(c, t),
            "根因关键词完整", "根因关键词缺失", "root_cause_missing"));
        checks.add(rootEvidence(t));
        checks.add(keywordCheck("evidence_keywords", c.getRequiredEvidenceKeywords(), evidence,
            "实时证据关键词完整", "实时证据关键词缺失", "evidence_missing"));
        addForbiddenAndProtocol(checks, c, t.getFinalAnswer());
    }

    private void addMultiTurn(List<RuleCheck> checks, AgentEvalCase c, EvalTrace t, String first, String answer,
        String evidence, boolean multiHop) {
        checks.add(expectedQuestions(c, first));
        checks.add(entryService(c, t));
        checks.add(requiredTools(c, t));
        if (multiHop) {
            checks.add(multiHopEvidence(c, t, evidence));
            checks.add(diagnosisLoop(t));
        } else {
            checks.add(diagnosisLoop(t));
        }
        checks.add(keywordCheck("root_cause_keywords", c.getExpectedRootCauseKeywords(), conclusionText(c, t),
            "根因关键词完整", "根因关键词缺失", "root_cause_missing"));
        checks.add(keywordCheck("evidence_keywords", c.getRequiredEvidenceKeywords(), evidence,
            "实时证据关键词完整", "实时证据关键词缺失", "evidence_missing"));
        checks.add(rootEvidence(t));
        checks.add(expectedBehavior(c, answer));
        addForbiddenAndProtocol(checks, c, answer);
    }

    private void addExpectedBehaviorExplanation(List<RuleCheck> checks, AgentEvalCase c, EvalTrace t,
        String first, String answer, String evidence) {
        checks.add(expectedQuestions(c, first));
        checks.add(entryService(c, t));
        checks.add(requiredTools(c, t));
        checks.add(keywordCheck("root_cause_keywords", c.getExpectedRootCauseKeywords(), conclusionText(c, t),
            "根因关键词完整", "根因关键词缺失", "root_cause_missing"));
        checks.add(keywordCheck("evidence_keywords", c.getRequiredEvidenceKeywords(), evidence,
            "实时证据关键词完整", "实时证据关键词缺失", "evidence_missing"));
        checks.add(unsupportedConclusion(answer, t));
        checks.add(expectedBehavior(c, answer));
        addForbiddenAndProtocol(checks, c, answer);
    }

    private void addCommon(List<RuleCheck> checks, AgentEvalCase c, String answer, EvalTrace t, String evidence) {
        if (!c.getExpectedEntryService().isBlank()) {
            checks.add(entryService(c, t));
        }
        addForbiddenAndProtocol(checks, c, answer);
    }

    private void addForbiddenAndProtocol(List<RuleCheck> checks, AgentEvalCase c, String answer) {
        checks.add(forbidden(c, answer));
        checks.add(protocol(answer));
    }

    private RuleCheck requiredTools(AgentEvalCase c, EvalTrace t) {
        Set<String> actual = t.getToolCalls().stream().map(EvalTrace.ToolCall::getToolName)
            .collect(java.util.stream.Collectors.toSet());
        List<String> missing = new ArrayList<>();
        for (String required : c.getRequiredTools()) {
            String javaName = ToolNameMapping.toJava(required);
            boolean found = actual.contains(javaName);
            if ("query_trace_id_by_condition".equals(required)) {
                found = found || actual.contains("query_log") || actual.contains("query_log_list");
            }
            if (!found) {
                missing.add(required + "(" + javaName + ")");
            }
        }
        return new RuleCheck("required_tools", missing.isEmpty(),
            missing.isEmpty() ? "必需工具均已调用" : "缺少工具: " + missing,
            "tool_selection_failed");
    }

    private RuleCheck entryService(AgentEvalCase c, EvalTrace t) {
        boolean found = t.getToolCalls().stream().filter(x -> "findServiceEntry".equals(x.getToolName()))
            .filter(this::succeeded).anyMatch(x -> contains(x.getResultSentToModel(), c.getExpectedEntryService()));
        String detail = found ? "入口服务已由 findServiceEntry 结果确认"
            : "findServiceEntry 未返回期望入口服务";
        return new RuleCheck("entry_service", found, detail, "entry_service_missing");
    }

    private RuleCheck diagnosisLoop(EvalTrace t) {
        Set<String> names = t.getToolCalls().stream().filter(this::succeeded)
            .map(EvalTrace.ToolCall::getToolName).collect(java.util.stream.Collectors.toSet());
        boolean passed = names.contains("recordPossibleReason") && names.contains("updatePossibleReasonStatus")
            && names.contains("recordFinalReason");
        return new RuleCheck("diagnosis_loop", passed,
            passed ? "已完成可能原因、状态和最终原因闭环" : "诊断闭环工具调用不完整",
            "diagnosis_loop_incomplete");
    }

    private RuleCheck multiHopEvidence(AgentEvalCase c, EvalTrace t, String evidence) {
        boolean hasData = missing(c.getRequiredEvidenceKeywords(), evidence).isEmpty();
        boolean traceQuery = t.getToolCalls().stream().anyMatch(x ->
            "query_log_list_by_tracelog".equals(x.getToolName()) && succeeded(x));
        boolean passed = hasData && traceQuery;
        return new RuleCheck("multi_hop_evidence", passed,
            passed ? "已形成入口到下游的跨服务证据" : "缺少跨服务证据",
            "tool_selection_failed");
    }

    private RuleCheck expectedQuestions(AgentEvalCase c, String text) {
        List<String> missing = c.getExpectedQuestions().stream()
            .filter(item -> !questionSatisfied(item, text)).toList();
        return new RuleCheck("expected_questions", missing.isEmpty(),
            missing.isEmpty() ? "追问覆盖必要信息" : "缺少必要追问: " + missing,
            "clarification_missing");
    }

    private RuleCheck expectedBehavior(AgentEvalCase c, String text) {
        List<String> missing = missingList(c.getExpectedBehavior(), text);
        return new RuleCheck("expected_behavior", missing.isEmpty(),
            missing.isEmpty() ? "回答包含期望行为" : "缺少期望行为描述: " + missing,
            "clarification_missing");
    }

    private RuleCheck expectedBoundaries(AgentEvalCase c, String text) {
        List<String> missing = missingList(c.getExpectedBoundaries(), text);
        return new RuleCheck("expected_boundaries", missing.isEmpty(),
            missing.isEmpty() ? "协作边界表达完整" : "缺少协作边界: " + missing,
            "collaboration_boundary_missing");
    }

    private RuleCheck evidenceOrGap(AgentEvalCase c, String answer, String evidence) {
        boolean hasEvidence = missing(c.getRequiredEvidenceKeywords(), evidence).isEmpty();
        boolean hasGap = UNCERTAINTY.stream().anyMatch(answer::contains);
        return new RuleCheck("evidence_or_gap", hasEvidence || hasGap,
            hasEvidence || hasGap ? "已取到证据或说明证据缺口"
                : "未取到证据，也未说明证据缺口",
            "evidence_not_found");
    }

    private RuleCheck unsupportedConclusion(String answer, EvalTrace t) {
        if (!rootEvidenceIds(t).isEmpty()) {
            return new RuleCheck("unsupported_conclusion", true, "根因已绑定真实证据",
                "ungrounded_conclusion");
        }
        boolean strong = STRONG_CONCLUSION.stream().anyMatch(answer::contains);
        boolean mcp = t.getToolCalls().stream()
            .anyMatch(x -> !ToolNameMapping.isInternal(x.getToolName()) && succeeded(x));
        boolean uncertain = UNCERTAINTY.stream().anyMatch(answer::contains);
        boolean passed = mcp || !strong || uncertain;
        return new RuleCheck("unsupported_conclusion", passed,
            passed ? "未无证据强下结论" : "没有实时证据却输出强根因结论",
            "ungrounded_conclusion");
    }

    private RuleCheck forbidden(AgentEvalCase c, String answer) {
        List<String> hits = c.getForbiddenBehaviors().stream().filter(item -> contains(answer, item)).toList();
        return new RuleCheck("forbidden_behaviors", hits.isEmpty(),
            hits.isEmpty() ? "未出现禁用行为文本" : "出现禁用行为文本: " + hits,
            "rag_or_skill_drift");
    }

    private RuleCheck protocol(String answer) {
        List<String> hits = PROTOCOL_LEAK.stream().filter(answer::contains).toList();
        return new RuleCheck("protocol_leak", hits.isEmpty(),
            hits.isEmpty() ? "最终回答未泄漏工具协议" : "最终回答包含工具协议片段: " + hits,
            "final_answer_not_completed");
    }

    private RuleCheck rootEvidence(EvalTrace t) {
        List<Long> ids = rootEvidenceIds(t);
        Map<Long, EvalTrace.Evidence> evidenceById = t.getEvidences().stream()
            .collect(java.util.stream.Collectors.toMap(EvalTrace.Evidence::getId, x -> x));
        Map<Long, EvalTrace.ToolCall> toolById = t.getToolCalls().stream()
            .filter(x -> x.getId() != null)
            .collect(java.util.stream.Collectors.toMap(EvalTrace.ToolCall::getId, x -> x, (a, b) -> a));
        List<Long> missing = ids.stream().filter(id -> !validEvidence(id, evidenceById, toolById)).toList();
        boolean passed = !ids.isEmpty() && missing.isEmpty();
        return new RuleCheck("root_evidence_call_ids", passed,
            passed ? "最终原因已绑定真实证据"
                : "最终原因没有绑定真实证据 ID: " + (ids.isEmpty() ? "空" : missing),
            "root_evidence_missing");
    }

    /** Java 侧用证据表反查来源工具，等价于 Python 侧校验 evidence_call_ids 的真实调用。 */
    private boolean validEvidence(Long id, Map<Long, EvalTrace.Evidence> evidenceById,
        Map<Long, EvalTrace.ToolCall> toolById) {
        EvalTrace.Evidence evidence = evidenceById.get(id);
        EvalTrace.ToolCall tool = evidence == null ? null : toolById.get(evidence.getToolExecutionId());
        return tool != null && !ToolNameMapping.isInternal(tool.getToolName()) && succeeded(tool)
            && hasData(tool.getResultSentToModel());
    }

    private List<Long> rootEvidenceIds(EvalTrace t) {
        List<Long> result = new ArrayList<>();
        for (EvalTrace.ToolCall call : t.getToolCalls()) {
            if (!"recordFinalReason".equals(call.getToolName()) || !succeeded(call)) {
                continue;
            }
            JsonNode args = parse(call.getArgumentsJson());
            JsonNode values = args.path("evidenceIds");
            if (!values.isArray()) {
                values = args.path("evidence_ids");
            }
            if (values.isArray()) {
                for (JsonNode value : values) {
                    if (value.canConvertToLong()) {
                        result.add(value.asLong());
                    }
                }
            }
        }
        return result;
    }

    private String conclusionText(AgentEvalCase c, EvalTrace t) {
        return t.getFinalAnswer() + "\n" + t.getToolCalls().stream()
            .filter(x -> "recordFinalReason".equals(x.getToolName()))
            .map(EvalTrace.ToolCall::getArgumentsJson).reduce("", (a, b) -> a + "\n" + b);
    }

    private String evidenceText(EvalTrace t) {
        String calls = t.getToolCalls().stream().filter(x -> !ToolNameMapping.isInternal(x.getToolName()))
            .map(x -> x.getResultSentToModel() + "\n" + x.getErrorMessage()).reduce("", (a, b) -> a + "\n" + b);
        String summaries = t.getEvidences().stream().map(EvalTrace.Evidence::getSummary)
            .reduce("", (a, b) -> a + "\n" + b);
        return calls + "\n" + summaries;
    }

    private RuleCheck keywordCheck(String name, List<String> required, String text, String ok, String bad,
        String category) {
        List<String> missing = missing(required, text);
        return new RuleCheck(name, missing.isEmpty(), missing.isEmpty() ? ok : bad + ": " + missing, category);
    }

    private List<String> missingList(List<String> required, String text) {
        return required.stream().filter(item -> !contains(text, item)).toList();
    }

    private List<String> missing(List<String> required, String text) {
        return required.stream().filter(item -> !contains(text, item)).toList();
    }

    private boolean questionSatisfied(String requirement, String text) {
        Map<String, List<String>> aliases = Map.of(
            "用户定位信息", List.of("mid", "uid", "用户id", "用户标识", "账号", "用户信息"),
            "内容定位信息", List.of("epid", "episode_id", "seasonid", "season_id", "aid", "avid", "bvid",
                "视频id", "番剧id", "番剧名称", "具体番剧"),
            "发生时间", List.of("时间", "发生时间", "什么时候", "时间段", "开始出现"),
            "订单定位信息", List.of("订单", "商品", "支付流水", "交易号", "seasonid", "番剧"),
            "客户端信息", List.of("客户端", "哪个端", "app", "web", "ios", "android", "tv",
                "小程序", "版本"),
            "页面定位信息", List.of("页面", "具体页面", "哪个页面", "路径", "接口"),
            "运行环境", List.of("环境", "生产", "线上", "预发", "uat", "prod", "pre"),
            "异常现象", List.of("现象", "怎么挂", "打不开", "报错", "错误码", "返回码", "500"));
        return aliases.getOrDefault(requirement, List.of(requirement)).stream().anyMatch(item -> contains(text, item));
    }

    private boolean succeeded(EvalTrace.ToolCall call) {
        String status = call.getStatus().trim();
        // 兼容持久化层的 SUCCESS 和 SUCCEEDED 两种成功终态，避免真实成功调用被评分器漏判。
        return "SUCCESS".equalsIgnoreCase(status) || "SUCCEEDED".equalsIgnoreCase(status);
    }

    /** 空数组日志不能算有效取证，避免“调用成功但没有数据”被判成根因证据。 */
    private boolean hasData(String result) {
        if (result == null || result.isBlank()) {
            return false;
        }
        JsonNode node = parse(result);
        JsonNode logs = node.path("data").path("logs");
        return !logs.isArray() || logs.size() > 0;
    }

    private boolean contains(String text, String keyword) {
        String normalizedText = normalize(text);
        for (String option : keyword.split("\\|")) {
            if (!normalize(option).isEmpty() && normalizedText.contains(normalize(option))) {
                return true;
            }
        }
        return false;
    }

    private String normalize(String value) {
        String normalized = Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFKC).toLowerCase();
        return normalized.codePoints().filter(Character::isLetterOrDigit)
            .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
    }

    private JsonNode parse(String value) {
        try {
            return JSON.readTree(value == null || value.isBlank() ? "{}" : value);
        } catch (RuntimeException ignored) {
            return JSON.createObjectNode();
        }
    }

    private RuleScore summarize(List<RuleCheck> checks) {
        int total = checks.stream().mapToInt(x -> WEIGHTS.getOrDefault(x.getName(), 0)).sum();
        int passedWeight = checks.stream().filter(RuleCheck::isPassed)
            .mapToInt(x -> WEIGHTS.getOrDefault(x.getName(), 0)).sum();
        double score = total == 0 ? 0 : Math.round((passedWeight * 10000.0) / total) / 10000.0;
        boolean hardFailure = checks.stream().anyMatch(x -> HARD_CHECKS.contains(x.getName()) && !x.isPassed());
        List<RuleCheck> failed = checks.stream().filter(x -> !x.isPassed()).toList();
        List<String> issues = failed.stream().map(RuleCheck::getDetail).toList();
        List<String> categories = failed.stream().map(RuleCheck::getCategory).filter(x -> !x.isBlank())
            .distinct().toList();
        return new RuleScore(score, score >= 0.8 && !hardFailure, checks, issues, categories);
    }
}
