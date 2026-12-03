package com.aiagent.eval.devops;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import tools.jackson.databind.ObjectMapper;

/** 执行 Java Agent 端到端评测并生成 JSON、Markdown 报告。 */
public final class AgentEvalRunner {

    private static final DateTimeFormatter REPORT_TIME = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS");
    private static final String REPORT_ROOT = "reports";
    private static final String REPORT_HISTORY = "调试记录";

    private final ObjectMapper objectMapper;
    private final EvalResourceLoader resourceLoader;
    private final EvalCaseScorer scorer;

    public AgentEvalRunner(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.resourceLoader = new EvalResourceLoader(objectMapper);
        this.scorer = new EvalCaseScorer();
    }

    /** 按命令行参数执行评测，基础设施故障与 Agent 质量结果分开统计。 */
    public RunSummary run(Arguments arguments) throws Exception {
        Path evalDir = arguments.evalDir();
        Path fallbackCasePath = evalDir.resolve("entry_development".equals(arguments.suite())
            ? "入口服务端到端开发集.json" : "cases.json");
        Path suitePath = evalDir.resolve("suites.json");
        Path defaultCasePath = arguments.caseFile() == null
            ? resourceLoader.resolveSuiteCasePath(suitePath, arguments.suite(), fallbackCasePath)
            : Path.of(arguments.caseFile());
        Path casePath = defaultCasePath;
        List<AgentEvalCase> cases = resourceLoader.loadCases(casePath);
        if (arguments.suite() != null) {
            cases = resourceLoader.selectSuite(evalDir.resolve("suites.json"), arguments.suite(), cases);
        }
        cases = filterCases(cases, arguments);
        AgentEvalHttpClient client = new AgentEvalHttpClient(arguments.baseUrl(), arguments.tenantId(),
            arguments.userId(), objectMapper);
        client.checkHealth(arguments.healthPath());
        List<CaseResult> results = new ArrayList<>();
        for (AgentEvalCase item : cases) {
            results.add(runOne(client, item, arguments.skipJudge()));
        }
        Map<String, Object> baselineComparison = compareBaseline(arguments.compareBaseline(), results);
        Path output = arguments.outputDir() == null
            ? uniqueOutput(evalDir.resolve("reports/调试记录/" + REPORT_TIME.format(LocalDateTime.now()) + "_"
                + (arguments.suite() == null ? "custom" : arguments.suite())))
            : Path.of(arguments.outputDir());
        Files.createDirectories(output);
        writeReports(output, arguments, results, baselineComparison);
        writeNavigationFiles(evalDir, output, arguments, results, baselineComparison);
        writeBaseline(arguments.writeBaseline(), results);
        return new RunSummary(output, results);
    }

    /** 同一毫秒内重复运行时追加序号，保证历史批次不会被覆盖。 */
    private Path uniqueOutput(Path original) {
        Path candidate = original;
        int suffix = 2;
        while (Files.exists(candidate)) {
            candidate = Path.of(original + "_" + suffix++);
        }
        return candidate;
    }

    private CaseResult runOne(AgentEvalHttpClient client, AgentEvalCase item, boolean skipJudge) {
        if ("infrastructure_failure_simulation".equals(item.getExecutionMode())) {
            return CaseResult.infrastructure(item, "按用例定义模拟基础设施不可用");
        }
        try {
            EvalTrace trace = client.runCase(item);
            if (!"COMPLETED".equalsIgnoreCase(trace.getStatus())) {
                String error = formatTaskFailure(trace);
                return isInfrastructureFailure(trace, error)
                    ? CaseResult.infrastructure(item, error, trace) : CaseResult.failed(item, error, trace);
            }
            RuleScore score = scorer.score(item, trace);
            JudgeResult judge = skipJudge ? JudgeResult.skipped() : judge(client, item, trace, score);
            return CaseResult.completed(item, trace, score, judge);
        } catch (Exception exception) {
            return CaseResult.failed(item, exception.getClass().getSimpleName() + ": " + exception.getMessage());
        }
    }

    /** 任务没有完成时记录权威错误信息，不把执行失败误算成智能体能力失败。 */
    private String formatTaskFailure(EvalTrace trace) {
        String code = trace.getErrorCode().isBlank() ? "TASK_NOT_COMPLETED" : trace.getErrorCode();
        String message = trace.getErrorMessage().isBlank()
            ? "任务未进入可评分的 COMPLETED 状态" : trace.getErrorMessage();
        return code + ": " + message;
    }

    /** 仅依据错误码和错误文本识别可直接确认的外部依赖失败。 */
    private boolean isInfrastructureFailure(EvalTrace trace, String error) {
        String text = error.toLowerCase();
        boolean textMatched = text.contains("quota") || text.contains("rate limit") || text.contains("429")
            || text.contains("timeout") || text.contains("timed out") || text.contains("connection")
            || text.contains("refused") || text.contains("unavailable") || text.contains("gateway")
            || text.contains("额度") || text.contains("超时") || text.contains("连接");
        if (textMatched) { return true; }
        return trace.getModelCalls().stream().map(EvalTrace.ModelCall::getErrorType)
            .map(String::toLowerCase).anyMatch(type -> type.contains("permissiondenied")
                || type.contains("ratelimit") || type.contains("timeout")
                || type.contains("connection") || type.contains("unavailable"));
    }

    private JudgeResult judge(AgentEvalHttpClient client, AgentEvalCase item, EvalTrace trace, RuleScore score) {
        try {
            return client.judge(item, trace, score);
        } catch (Exception exception) {
            return JudgeResult.failed(exception.getClass().getSimpleName() + ": " + exception.getMessage());
        }
    }

    private List<AgentEvalCase> filterCases(List<AgentEvalCase> cases, Arguments args) {
        List<AgentEvalCase> result = cases.stream()
            .filter(item -> args.caseIds().isEmpty() || args.caseIds().contains(item.getCaseId()))
            .filter(item -> args.caseType() == null || args.caseType().equals(item.getCaseType()))
            .toList();
        if (args.limit() != null && result.size() > args.limit()) {
            return result.subList(0, args.limit());
        }
        if (result.isEmpty()) {
            throw new IllegalArgumentException("筛选后没有可执行的 Case");
        }
        return result;
    }

    private void writeReports(Path output, Arguments args, List<CaseResult> results,
        Map<String, Object> baselineComparison) throws IOException {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("suite", args.suite());
        report.put("generated_at", LocalDateTime.now().toString());
        report.put("valid_eval_run", results.stream().noneMatch(x -> !"completed".equals(x.executionStatus))
            && results.stream().anyMatch(x -> "completed".equals(x.executionStatus)));
        report.put("metrics", metrics(results));
        report.put("baseline_comparison", baselineComparison);
        report.put("results", results);
        Files.writeString(output.resolve("report.json"), objectMapper.writeValueAsString(report));
        Files.writeString(output.resolve("report.md"), markdown(args, results));
        writeCaseDetails(output, results);
    }

    /** 生成固定入口和跨批次问题跟踪，方便直接阅读，不要求查看数据库。 */
    private void writeNavigationFiles(Path evalDir, Path output, Arguments args, List<CaseResult> results,
        Map<String, Object> baselineComparison) throws IOException {
        Path reportsRoot = evalDir.resolve(REPORT_ROOT);
        Files.createDirectories(reportsRoot);
        writeEntryFile(reportsRoot, output, args, results, baselineComparison);
        writeIssueLedger(reportsRoot);
    }

    private void writeEntryFile(Path reportsRoot, Path output, Arguments args, List<CaseResult> results,
        Map<String, Object> baselineComparison) throws IOException {
        String reportLink = linkFrom(reportsRoot, output.resolve("report.md"));
        StringBuilder text = new StringBuilder("# 排障评测报告入口\n\n");
        text.append("最新批次：[").append(output.getFileName()).append("](").append(reportLink).append(")\n\n");
        String notice = "本入口只展示程序已确认的事实；无法由执行记录确定的原因"
            + "统一标记为“待归因”。";
        text.append(notice).append("\n\n");
        long eligible = results.stream().filter(x -> x.ruleScore != null).count();
        text.append("## 最新批次总览\n\n");
        text.append("- 计划 Case：").append(results.size()).append('\n');
        text.append("- 有效能力评测：").append(eligible).append('\n');
        text.append("- 规则通过：").append(results.stream().filter(CaseResult::isPassed).count()).append('\n');
        long capabilityFailed = results.stream().filter(x -> x.ruleScore != null && !x.isPassed()).count();
        text.append("- 能力失败：").append(capabilityFailed).append('\n');
        text.append("- 基础设施失败：")
            .append(results.stream().filter(x -> "infra_failed".equals(x.executionStatus)).count()).append('\n');
        text.append("- 执行失败：")
            .append(results.stream().filter(x -> "execution_failed".equals(x.executionStatus)).count()).append('\n');
        text.append("- 基线对比：").append(baselineComparison.get("summary")).append("\n\n");
        text.append("## 最新批次待处理清单\n\n");
        text.append("| Case | 结果 | 第一处偏差 | 问题归属 | 处理状态 |\n|---|---|---|---|---|\n");
        for (CaseResult result : results) {
            if (result.isPassed()) { continue; }
            FailureAttribution attribution = result.getAttribution();
            text.append("| [").append(result.caseData.getCaseId()).append("](")
                .append(linkFrom(reportsRoot, output.resolve("cases")
                    .resolve(safeName(result.caseData.getCaseId()) + ".md")))
                .append(") | ").append(result.displayResult()).append(" | ")
                .append(attribution.getFirstDeviation()).append(" | ").append(attribution.getOwnership())
                .append(" | ").append(result.processStatus()).append(" |\n");
        }
        if (results.stream().allMatch(CaseResult::isPassed)) {
            text.append("| - | 本批次没有待处理失败 Case | - | - | 已完成 |\n");
        }
        text.append("\n## 需要查看的文件\n\n");
        text.append("- [本批次完整报告](").append(reportLink).append(")\n");
        text.append("- [问题跟踪](问题跟踪.md)\n");
        text.append("- 运行参数：suite=`").append(args.suite()).append("`，Case 数量：")
            .append(results.size()).append("\n");
        Files.writeString(reportsRoot.resolve("README.md"), text.toString());
    }

    /** 按每个 Case 的最新结果生成跨批次台账，历史报告仍保留原始事实。 */
    private void writeIssueLedger(Path reportsRoot) throws IOException {
        Map<String, IssueSnapshot> latest = new HashMap<>();
        Path history = reportsRoot.resolve(REPORT_HISTORY);
        if (Files.exists(history)) {
            try (var paths = Files.list(history)) {
                for (Path batch : paths.filter(Files::isDirectory).sorted().toList()) {
                    Path report = batch.resolve("report.json");
                    if (!Files.exists(report)) { continue; }
                    var root = objectMapper.readTree(Files.readString(report));
                    for (var item : root.path("results")) {
                        String caseId = item.path("caseData").path("caseId").asText("");
                        if (caseId.isBlank()) { caseId = item.path("case_id").asText(""); }
                        if (!caseId.isBlank()) { latest.put(caseId, new IssueSnapshot(batch, item)); }
                    }
                }
            }
        }
        StringBuilder text = new StringBuilder("# 排障评测问题跟踪\n\n");
        text.append("每个 Case 只取最新批次作为当前状态；历史批次链接保留在对应报告中。")
            .append("\n\n");
        text.append("| Case | 当前结论 | 第一处偏差 | 问题归属 | 状态 | 最新批次 |\n")
            .append("|---|---|---|---|---|---|\n");
        latest.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            var item = entry.getValue().result();
            String status = item.path("executionStatus").asText("");
            boolean passed = item.path("ruleScore").path("passed").asBoolean(false);
            String current = passed ? "规则通过"
                : ("infra_failed".equals(status) ? "基础设施失败"
                    : ("execution_failed".equals(status) ? "执行失败" : "规则失败"));
            String process = passed ? "已验证通过"
                : ("infra_failed".equals(status) ? "等待依赖恢复" : "待修复");
            var attribution = item.path("attribution");
            text.append("| ").append(entry.getKey()).append(" | ").append(current).append(" | ")
                .append(attribution.path("firstDeviation").asText("未确定")).append(" | ")
                .append(attribution.path("ownership").asText("未确定")).append(" | ").append(process)
                .append(" | ").append(entry.getValue().batch().getFileName()).append(" |\n");
        });
        if (latest.isEmpty()) { text.append("| - | 尚无历史评测结果 | - | - | - | - |\n"); }
        Files.writeString(reportsRoot.resolve("问题跟踪.md"), text.toString());
    }

    private String linkFrom(Path root, Path target) {
        try {
            return root.toAbsolutePath().relativize(target.toAbsolutePath()).toString().replace('\\', '/');
        } catch (IllegalArgumentException exception) {
            return target.toAbsolutePath().toString();
        }
    }

    private String safeName(String value) {
        return value.replaceAll("[^a-zA-Z0-9\\-_一-龥]", "_");
    }

    /** 为失败 Case 生成按固定顺序阅读的详情文件。 */
    private void writeCaseDetails(Path output, List<CaseResult> results) throws IOException {
        Path casesDir = output.resolve("cases");
        Files.createDirectories(casesDir);
        for (CaseResult result : results) {
            if (result.isPassed()) { continue; }
            FailureAttribution attribution = result.getAttribution();
            StringBuilder text = new StringBuilder("# Case ").append(result.caseData.getCaseId()).append("\n\n");
            text.append("场景：").append(result.caseData.getTitle()).append("\n\n");
            text.append("## 结论\n\n");
            text.append("- 结果：").append(result.displayResult()).append("\n");
            text.append("- 结论状态：").append(attribution.getConclusionStatus()).append("\n");
            text.append("- 问题类型：").append(attribution.getProblemType()).append("\n");
            text.append("- 问题归属：").append(attribution.getOwnership()).append("\n");
            text.append("- 处理状态：").append(result.processStatus()).append("\n\n");
            text.append("## 第一处可确认偏差\n\n").append(attribution.getFirstDeviation()).append("\n\n");
            text.append("## 程序判定依据\n\n").append(attribution.getEvidence()).append("\n\n");
            if (result.ruleScore != null) {
                text.append("## 失败维度\n\n");
                for (RuleCheck check : result.ruleScore.getChecks()) {
                    if (!check.isPassed()) {
                        text.append("- `").append(check.getName()).append("`：").append(check.getDetail())
                            .append("（").append(check.getCategory()).append("）\n");
                    }
                }
                text.append("\n规则分：").append(result.ruleScore.getScore())
                    .append("；通过阈值：0.8；硬门禁：未通过。\n");
            }
            Files.writeString(casesDir.resolve(safeName(result.caseData.getCaseId()) + ".md"), text.toString());
        }
    }

    private Map<String, Object> compareBaseline(String baselinePath, List<CaseResult> results) throws IOException {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "not_configured");
        result.put("summary", "未配置基线文件");
        result.put("new_failures", List.of());
        result.put("resolved_failures", List.of());
        result.put("score_regressions", List.of());
        if (baselinePath == null) {
            return result;
        }
        Path path = Path.of(baselinePath);
        if (!Files.exists(path)) {
            return result;
        }
        JsonBaseline baseline = new JsonBaseline(objectMapper.readTree(Files.readString(path)));
        List<String> newFailures = new ArrayList<>();
        List<String> resolved = new ArrayList<>();
        List<Map<String, Object>> regressions = new ArrayList<>();
        for (CaseResult current : results) {
            if (!"completed".equals(current.executionStatus)) { continue; }
            var old = baseline.cases().get(current.caseData.getCaseId());
            if (old == null) { continue; }
            boolean nowPassed = current.ruleScore != null && current.ruleScore.isPassed();
            boolean wasPassed = old.path("rule_passed").asBoolean(false);
            if (wasPassed && !nowPassed) { newFailures.add(current.caseData.getCaseId()); }
            if (!wasPassed && nowPassed) { resolved.add(current.caseData.getCaseId()); }
            double oldScore = old.path("rule_score").asDouble(0);
            if (current.ruleScore.getScore() < oldScore) {
                regressions.add(Map.of("case_id", current.caseData.getCaseId(), "baseline_score", oldScore,
                    "current_score", current.ruleScore.getScore()));
            }
        }
        result.put("status", "compared");
        result.put("summary", "新增失败 " + newFailures.size() + " 个，已解决失败 " + resolved.size()
            + " 个，分数下降 " + regressions.size() + " 个");
        result.put("new_failures", newFailures);
        result.put("resolved_failures", resolved);
        result.put("score_regressions", regressions);
        return result;
    }

    private void writeBaseline(String baselinePath, List<CaseResult> results) throws IOException {
        if (baselinePath == null || results.stream().anyMatch(x -> !"completed".equals(x.executionStatus))) {
            return;
        }
        Map<String, Object> baseline = new LinkedHashMap<>();
        baseline.put("generated_at", LocalDateTime.now().toString());
        Map<String, Object> cases = new LinkedHashMap<>();
        for (CaseResult item : results) {
            cases.put(item.caseData.getCaseId(), Map.of("rule_passed", item.ruleScore.isPassed(),
                "rule_score", item.ruleScore.getScore(), "failure_categories",
                item.ruleScore.getFailureCategories(), "tool_path",
                item.trace.getToolCalls().stream().map(EvalTrace.ToolCall::getToolName).toList()));
        }
        baseline.put("cases", cases);
        Path path = Path.of(baselinePath);
        Files.createDirectories(path.toAbsolutePath().getParent());
        Files.writeString(path, objectMapper.writeValueAsString(baseline));
    }

    private Map<String, Object> metrics(List<CaseResult> results) {
        List<CaseResult> eligible = results.stream().filter(x -> "completed".equals(x.executionStatus)).toList();
        long passed = eligible.stream().filter(x -> x.ruleScore != null && x.ruleScore.isPassed()).count();
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("total", results.size());
        metrics.put("eligible", eligible.size());
        metrics.put("infra_failed", results.stream().filter(x -> !"completed".equals(x.executionStatus)).count());
        metrics.put("agent_passed", passed);
        metrics.put("agent_failed", eligible.size() - passed);
        metrics.put("agent_pass_rate", eligible.isEmpty() ? null : round(passed * 1.0 / eligible.size()));
        long judgeSuccess = results.stream().filter(x -> x.judge != null
            && "success".equals(x.judge.getStatus())).count();
        metrics.put("judge_success", judgeSuccess);
        metrics.put("judge_success_rate", results.isEmpty() ? 0 : round(judgeSuccess * 1.0 / results.size()));
        metrics.put("observability", observability(results));
        Map<String, Map<String, Object>> dimensions = new LinkedHashMap<>();
        for (CaseResult item : eligible) {
            for (RuleCheck check : item.ruleScore.getChecks()) {
                Map<String, Object> value = dimensions.computeIfAbsent(check.getName(), ignored -> {
                    Map<String, Object> map = new LinkedHashMap<>();
                    map.put("total", 0L);
                    map.put("passed", 0L);
                    return map;
                });
                value.put("total", (Long) value.get("total") + 1);
                if (check.isPassed()) { value.put("passed", (Long) value.get("passed") + 1); }
            }
        }
        dimensions.forEach((ignored, value) -> value.put("pass_rate",
            round((Long) value.get("passed") * 1.0 / (Long) value.get("total"))));
        metrics.put("dimensions", dimensions);
        return metrics;
    }

    private String markdown(Arguments args, List<CaseResult> results) {
        StringBuilder text = new StringBuilder("# Java Agent Eval\n\n");
        text.append("- suite: ").append(args.suite()).append('\n');
        text.append("- 规则评分：加权分达到 0.8 且所有硬门禁通过才算通过\n");
        text.append("- 评测时间：").append(LocalDateTime.now()).append("\n\n");
        text.append("## 总览\n\n");
        text.append("- 计划 Case：").append(results.size()).append('\n');
        text.append("- 有效能力评测：").append(results.stream().filter(x -> x.ruleScore != null).count())
            .append('\n');
        text.append("- 规则通过：").append(results.stream().filter(CaseResult::isPassed).count()).append('\n');
        text.append("- 基础设施失败：")
            .append(results.stream().filter(x -> "infra_failed".equals(x.executionStatus)).count()).append('\n');
        text.append("- 执行失败：")
            .append(results.stream().filter(x -> "execution_failed".equals(x.executionStatus)).count())
            .append("\n\n");
        appendObservability(text, results);
        text.append("## Case 清单\n\n");
        text.append("| Case | 执行状态 | 规则分 | 通过 | Judge | 第一处偏差 | 失败项 |\n")
            .append("|---|---|---:|---|---|---|---|\n");
        for (CaseResult item : results) {
            String score = item.ruleScore == null ? "-" : String.valueOf(item.ruleScore.getScore());
            String passed = item.ruleScore == null ? "-" : String.valueOf(item.ruleScore.isPassed());
            String judge = item.judge == null ? "-" : item.judge.getStatus();
            String issues = item.ruleScore == null ? item.error : String.join("；", item.ruleScore.getIssues());
            String deviation = item.getAttribution().getFirstDeviation();
            text.append('|').append(item.caseData.getCaseId()).append('|').append(item.executionStatus).append('|')
                .append(score).append('|').append(passed).append('|').append(judge).append('|')
                .append(deviation).append('|').append(issues.replace('|', '/')).append("|\n");
        }
        return text.toString();
    }

    /** 只聚合已经取得追踪快照的任务，执行链路完全失败时由缺失数量体现。 */
    private EvalObservabilityStats observability(List<CaseResult> results) {
        return EvalObservabilityStats.from(results.stream().map(CaseResult::getTrace)
            .filter(java.util.Objects::nonNull).toList());
    }

    /** 报告直接展示核心观测值，无需依赖 Prometheus 或数据库查询工具。 */
    private void appendObservability(StringBuilder text, List<CaseResult> results) {
        EvalObservabilityStats stats = observability(results);
        text.append("## 执行观测\n\n");
        text.append("- TTFT：样本 ").append(stats.getFirstToken().getSampleCount())
            .append("，缺失 ").append(stats.getFirstToken().getMissingCount())
            .append("，P50 ").append(formatMillis(stats.getFirstToken().getP50Ms()))
            .append("，P95 ").append(formatMillis(stats.getFirstToken().getP95Ms()))
            .append("，最大 ").append(formatMillis(stats.getFirstToken().getMaxMs())).append('\n');
        text.append("- 端到端：平均 ").append(formatMillis(stats.getEndToEnd().getAverageMs()))
            .append("，P95 ").append(formatMillis(stats.getEndToEnd().getP95Ms())).append('\n');
        text.append("- 模型：调用 ").append(stats.getModel().getCallCount())
            .append(" 次，成功 ").append(stats.getModel().getSucceededCount())
            .append(" 次，非成功 ").append(stats.getModel().getFailedCount())
            .append(" 次，用量完整 ").append(stats.getModel().getUsageAvailableCount())
            .append(" 次，缺失 ").append(stats.getModel().getUsageMissingCount())
            .append(" 次，模型耗时 P95 ")
            .append(formatMillis(stats.getModel().getDuration().getP95Ms())).append('\n');
        text.append("- Token：输入 ").append(stats.getModel().getPromptTokens())
            .append("，输出 ").append(stats.getModel().getCompletionTokens())
            .append("，合计 ").append(stats.getModel().getTotalTokens()).append('\n');
        if (!stats.getModel().getFailureTypes().isEmpty()) {
            text.append("- 模型失败类型：").append(stats.getModel().getFailureTypes()).append('\n');
        }
        text.append("- 工具：调用 ").append(stats.getTool().getCallCount())
            .append(" 次，成功 ").append(stats.getTool().getSucceededCount())
            .append(" 次，非成功 ").append(stats.getTool().getFailedCount())
            .append(" 次，P95 ").append(formatMillis(stats.getTool().getDuration().getP95Ms())).append("\n\n");
        appendCaseObservability(text, results);
        appendToolBreakdown(text, stats);
    }

    /** 每个 Case 一行，便于快速定位高 Token、高 TTFT 或高工具耗时任务。 */
    private void appendCaseObservability(StringBuilder text, List<CaseResult> results) {
        text.append("### Case 观测明细\n\n");
        text.append("| Case | 任务轮次 | TTFT P95 | 端到端耗时 | 模型调用 | 模型耗时 P95 | ")
            .append("输入 Token | 输出 Token | ")
            .append("工具调用 | 工具非成功 | 工具总耗时 |\n")
            .append("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|\n");
        for (CaseResult result : results) {
            EvalObservabilityStats stats = result.trace == null
                ? EvalObservabilityStats.from(List.of()) : EvalObservabilityStats.from(List.of(result.trace));
            text.append('|').append(result.caseData.getCaseId()).append('|').append(stats.getTurnCount()).append('|')
                .append(formatMillis(stats.getFirstToken().getP95Ms())).append('|')
                .append(formatMillis(stats.getEndToEnd().getMaxMs())).append('|')
                .append(stats.getModel().getCallCount()).append('|')
                .append(formatMillis(stats.getModel().getDuration().getP95Ms())).append('|')
                .append(stats.getModel().getPromptTokens())
                .append('|').append(stats.getModel().getCompletionTokens()).append('|')
                .append(stats.getTool().getCallCount()).append('|').append(stats.getTool().getFailedCount())
                .append('|').append(formatMillis(stats.getTool().getTotalDurationMs())).append("|\n");
        }
        text.append('\n');
    }

    /** 按工具名拆分调用量和耗时，判断瓶颈集中在哪个外部能力。 */
    private void appendToolBreakdown(StringBuilder text, EvalObservabilityStats stats) {
        text.append("### 工具观测明细\n\n");
        text.append("| 工具 | 调用 | 成功 | 非成功 | 平均耗时 | P95 |\n")
            .append("|---|---:|---:|---:|---:|---:|\n");
        for (EvalObservabilityStats.ToolNameStats tool : stats.getTool().getByName()) {
            text.append('|').append(tool.getToolName()).append('|').append(tool.getCallCount()).append('|')
                .append(tool.getSucceededCount()).append('|')
                .append(tool.getCallCount() - tool.getSucceededCount()).append('|')
                .append(formatMillis(tool.getDuration().getAverageMs())).append('|')
                .append(formatMillis(tool.getDuration().getP95Ms())).append("|\n");
        }
        if (stats.getTool().getByName().isEmpty()) {
            text.append("|-|0|0|0|-|-|\n");
        }
        text.append("\nP95 采用最近秩：`ceil(样本数 × 0.95)` 对应的真实样本值。\n\n");
    }

    private String formatMillis(Long value) {
        return value == null ? "-" : String.format(Locale.ROOT, "%.3fs", value / 1000.0);
    }

    private double round(double value) { return Math.round(value * 10000.0) / 10000.0; }

    /** 一条 Case 的执行和评分结果。 */
    public static final class CaseResult {
        private final AgentEvalCase caseData;
        private final String executionStatus;
        private final String error;
        private final EvalTrace trace;
        private final RuleScore ruleScore;
        private final JudgeResult judge;

        private CaseResult(AgentEvalCase caseData, String executionStatus, String error,
            EvalTrace trace, RuleScore ruleScore, JudgeResult judge) {
            this.caseData = caseData;
            this.executionStatus = executionStatus;
            this.error = error;
            this.trace = trace;
            this.ruleScore = ruleScore;
            this.judge = judge;
        }

        static CaseResult completed(AgentEvalCase c, EvalTrace t, RuleScore s, JudgeResult judge) {
            return new CaseResult(c, "completed", "", t, s, judge);
        }

        static CaseResult failed(AgentEvalCase c, String error) {
            return new CaseResult(c, "execution_failed", error, null, null, null);
        }

        static CaseResult failed(AgentEvalCase c, String error, EvalTrace trace) {
            return new CaseResult(c, "execution_failed", error, trace, null, null);
        }

        static CaseResult infrastructure(AgentEvalCase c, String error) {
            return new CaseResult(c, "infra_failed", error, null, null, null);
        }

        static CaseResult infrastructure(AgentEvalCase c, String error, EvalTrace trace) {
            return new CaseResult(c, "infra_failed", error, trace, null, null);
        }

        public AgentEvalCase getCaseData() { return caseData; }
        public String getExecutionStatus() { return executionStatus; }
        public String getError() { return error; }
        public EvalTrace getTrace() { return trace; }
        public RuleScore getRuleScore() { return ruleScore; }
        public JudgeResult getJudge() { return judge; }

        /** 生成可复核的确定性归因，不使用模型输出解释失败原因。 */
        public FailureAttribution getAttribution() {
            if ("infra_failed".equals(executionStatus)) {
                return new FailureAttribution("已确认", "基础设施执行失败", "外部基础设施",
                    "任务未进入可评分终态", "执行状态=infra_failed；原因=" + error);
            }
            if ("execution_failed".equals(executionStatus)) {
                return new FailureAttribution("已确认", "执行链路失败", "评测执行链路",
                    "任务未进入可评分终态", "执行状态=execution_failed；原因=" + error);
            }
            if (ruleScore == null || ruleScore.isPassed()) {
                return new FailureAttribution("已确认", "无失败", "无", "无", "所有规则和硬门禁通过");
            }
            RuleCheck first = ruleScore.getChecks().stream().filter(check -> !check.isPassed())
                .findFirst().orElse(null);
            String deviation = first == null ? "规则失败但没有失败项，评测程序需要复核"
                : first.getName() + "：" + first.getDetail();
            String evidence = first == null ? "规则分=" + ruleScore.getScore()
                : "规则项=" + first.getName() + "；分类=" + first.getCategory()
                    + "；详情=" + first.getDetail();
            evidence += "；仅确认输出未满足评测规则，不推断模型内部根因";
            String ownership = "智能体能力表现";
            return new FailureAttribution("已确认", "智能体能力评测失败", ownership, deviation, evidence);
        }

        public boolean isPassed() {
            return "completed".equals(executionStatus) && ruleScore != null && ruleScore.isPassed();
        }

        public String displayResult() {
            if (isPassed()) { return "规则通过"; }
            if ("infra_failed".equals(executionStatus)) { return "基础设施失败"; }
            if ("execution_failed".equals(executionStatus)) { return "执行失败"; }
            return "规则失败";
        }

        public String processStatus() {
            if (isPassed()) { return "已验证通过"; }
            if ("infra_failed".equals(executionStatus)) { return "等待依赖恢复"; }
            return "待修复";
        }
    }

    /** 问题台账读取的最新批次快照。 */
    private static final class IssueSnapshot {
        private final Path batch;
        private final tools.jackson.databind.JsonNode result;

        private IssueSnapshot(Path batch, tools.jackson.databind.JsonNode result) {
            this.batch = batch;
            this.result = result;
        }

        private Path batch() { return batch; }
        private tools.jackson.databind.JsonNode result() { return result; }
    }

    /** 评测运行后的报告位置和结果快照。 */
    public static final class RunSummary {
        private final Path output;
        private final List<CaseResult> results;

        RunSummary(Path output, List<CaseResult> results) {
            this.output = output;
            this.results = List.copyOf(results);
        }
        public Path output() { return output; }
        public List<CaseResult> results() { return results; }
    }

    /** 命令行参数，避免把环境配置散落在执行逻辑中。 */
    public static final class Arguments {
        private final Path evalDir;
        private final String baseUrl;
        private final String healthPath;
        private final String tenantId;
        private final String userId;
        private final String suite;
        private final String caseFile;
        private final String outputDir;
        private final String caseType;
        private final Integer limit;
        private final List<String> caseIds;
        private final String compareBaseline;
        private final String writeBaseline;
        private final boolean skipJudge;

        public Arguments(Path evalDir, String baseUrl, String healthPath, String tenantId, String userId,
            String suite, String caseFile, String outputDir, String caseType, Integer limit, List<String> caseIds,
            String compareBaseline, String writeBaseline, boolean skipJudge) {
            this.evalDir = evalDir;
            this.baseUrl = baseUrl;
            this.healthPath = healthPath;
            this.tenantId = tenantId;
            this.userId = userId;
            this.suite = suite;
            this.caseFile = caseFile;
            this.outputDir = outputDir;
            this.caseType = caseType;
            this.limit = limit;
            this.caseIds = List.copyOf(caseIds);
            this.compareBaseline = compareBaseline;
            this.writeBaseline = writeBaseline;
            this.skipJudge = skipJudge;
        }

        public Path evalDir() { return evalDir; }
        public String baseUrl() { return baseUrl; }
        public String healthPath() { return healthPath; }
        public String tenantId() { return tenantId; }
        public String userId() { return userId; }
        public String suite() { return suite; }
        public String caseFile() { return caseFile; }
        public String outputDir() { return outputDir; }
        public String caseType() { return caseType; }
        public Integer limit() { return limit; }
        public List<String> caseIds() { return caseIds; }
        public String compareBaseline() { return compareBaseline; }
        public String writeBaseline() { return writeBaseline; }
        public boolean skipJudge() { return skipJudge; }
    }

    /** 读取 Python 基线中的 case 摘要，字段缺失时按空对象兼容。 */
    private static final class JsonBaseline {
        private final tools.jackson.databind.JsonNode root;
        private JsonBaseline(tools.jackson.databind.JsonNode root) { this.root = root; }
        private Map<String, tools.jackson.databind.JsonNode> cases() {
            Map<String, tools.jackson.databind.JsonNode> values = new LinkedHashMap<>();
            for (var entry : root.path("cases").properties()) {
                values.put(entry.getKey(), entry.getValue());
            }
            return values;
        }
    }
}
