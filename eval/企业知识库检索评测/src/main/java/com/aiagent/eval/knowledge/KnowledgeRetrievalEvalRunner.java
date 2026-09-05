package com.aiagent.eval.knowledge;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 连接本地 rag-service 并执行企业知识库检索评测。 */
class KnowledgeRetrievalEvalRunner {

    private static final DateTimeFormatter RUN_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private final KnowledgeRetrievalEvalApplication.EvalOptions options;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient;

    KnowledgeRetrievalEvalRunner(KnowledgeRetrievalEvalApplication.EvalOptions options) {
        this.options = options;
        this.httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(options.timeoutSeconds))
            .build();
    }

    /**
     * 执行整批评测并返回报告目录。
     *
     * <p>执行步骤：1、加载并校验 Case；2、检查 rag-service 健康状态；3、逐条检索并汇总
     * 指标。</p>
     */
    Path run() throws IOException {
        List<KnowledgeRetrievalEvalCase> cases = loadCases(options.caseFile);
        HealthResult health = checkHealth();
        ReportData report = health.healthy ? executeCases(cases, health) : infrastructureReport(cases, health);
        return writeReports(report, cases);
    }

    /** 读取 JSONL，并只保留当前 split，防止 development/test 数据混跑。 */
    private List<KnowledgeRetrievalEvalCase> loadCases(Path caseFile) throws IOException {
        if (!Files.isRegularFile(caseFile)) {
            throw new IllegalArgumentException("评测集不存在：" + caseFile.toAbsolutePath());
        }
        List<KnowledgeRetrievalEvalCase> cases = new ArrayList<>();
        List<String> lines = Files.readAllLines(caseFile, StandardCharsets.UTF_8);
        for (int index = 0; index < lines.size(); index++) {
            String line = lines.get(index).trim();
            if (line.isEmpty()) {
                continue;
            }
            try {
                KnowledgeRetrievalEvalCase evalCase = KnowledgeRetrievalEvalCase.from(objectMapper.readTree(line));
                if (options.split.equals(evalCase.getSplit())) {
                    cases.add(evalCase);
                }
            } catch (RuntimeException exception) {
                throw new IllegalArgumentException("评测集第 " + (index + 1) + " 行格式错误", exception);
            }
        }
        if (cases.isEmpty()) {
            throw new IllegalArgumentException("split=" + options.split + " 没有可执行 Case");
        }
        return cases;
    }

    /** 健康检查失败时不计算能力分数，避免把依赖未启动误报成 Recall 结果。 */
    private HealthResult checkHealth() {
        long startedAt = System.nanoTime();
        try {
            HttpResult response = request("GET", options.healthUrl, null);
            boolean healthy = response.statusCode == 200
                && (response.body == null || !response.body.has("status")
                || "UP".equalsIgnoreCase(response.body.path("status").asText()));
            return new HealthResult(healthy, response.statusCode, response.body, response.rawBody,
                elapsedMillis(startedAt), null);
        } catch (Exception exception) {
            return new HealthResult(false, null, null, null, elapsedMillis(startedAt), message(exception));
        }
    }

    /** 服务可用时逐条调用，单条失败由评分器记录为 0 分并继续执行。 */
    private ReportData executeCases(List<KnowledgeRetrievalEvalCase> cases, HealthResult health) {
        List<KnowledgeRetrievalEvalScorer.ScoreResult> results = new ArrayList<>();
        for (int index = 0; index < cases.size(); index++) {
            KnowledgeRetrievalEvalCase evalCase = cases.get(index);
            System.out.println("知识库检索评测进度: " + (index + 1) + "/" + cases.size()
                + " " + evalCase.getCaseId());
            results.add(runCase(evalCase));
            delayIfNeeded(index, cases.size());
        }
        return new ReportData(health, results);
    }

    /** 服务不可用时保留基础设施信息，明确区分“未执行”和“检索能力为零”。 */
    private ReportData infrastructureReport(List<KnowledgeRetrievalEvalCase> cases, HealthResult health) {
        return new ReportData(health, List.of());
    }

    /** 执行单条检索请求并保留异常原因。 */
    private KnowledgeRetrievalEvalScorer.ScoreResult runCase(KnowledgeRetrievalEvalCase evalCase) {
        long startedAt = System.nanoTime();
        try {
            ObjectNode request = objectMapper.createObjectNode();
            request.put("query", evalCase.getQuery());
            request.put("knowledgeBaseId", options.knowledgeBaseId);
            request.put("topK", options.topK);
            HttpResult response = request("POST", options.endpoint, request);
            if (response.statusCode < 200 || response.statusCode >= 300) {
                throw new IllegalStateException("HTTP " + response.statusCode + "：" + response.rawBody);
            }
            return KnowledgeRetrievalEvalScorer.score(evalCase, response.body, elapsedMillis(startedAt), objectMapper);
        } catch (Exception exception) {
            return KnowledgeRetrievalEvalScorer.failed(evalCase, elapsedMillis(startedAt), message(exception),
                objectMapper);
        }
    }

    /** 评测批次之间主动限速，限速时间不计入单条请求延迟。 */
    private void delayIfNeeded(int index, int total) {
        if (options.requestDelayMillis == 0 || index + 1 >= total) {
            return;
        }
        try {
            Thread.sleep(options.requestDelayMillis);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("评测被中断", exception);
        }
    }

    /** 发送 JSON 请求，并统一解析成功和失败响应。 */
    private HttpResult request(String method, String url, ObjectNode body) throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(options.timeoutSeconds))
            .header("Accept", "application/json");
        if (body == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)));
        }
        HttpResponse<String> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        return new HttpResult(response.statusCode(), parseBody(response.body()), response.body());
    }

    private JsonNode parseBody(String body) {
        try {
            return objectMapper.readTree(body);
        } catch (Exception exception) {
            return null;
        }
    }

    /** 写入机器可读报告、逐条 JSONL 和便于人工查看的 Markdown 摘要。 */
    private Path writeReports(ReportData report, List<KnowledgeRetrievalEvalCase> cases) throws IOException {
        Path runDirectory = createRunDirectory(options.outputDir);
        ObjectNode reportJson = buildReportJson(report, cases);
        Files.writeString(runDirectory.resolve("report.json"), objectMapper.writeValueAsString(reportJson),
            StandardCharsets.UTF_8);
        writeCaseResults(runDirectory.resolve("case_results.jsonl"), report.results);
        Files.writeString(runDirectory.resolve("report.md"), renderMarkdown(reportJson), StandardCharsets.UTF_8);
        return runDirectory;
    }

    /** 用秒级时间目录保存每次运行，重复运行时自动追加序号避免覆盖历史报告。 */
    private Path createRunDirectory(Path outputDir) throws IOException {
        Path base = outputDir.resolve(LocalDateTime.now().format(RUN_TIME_FORMAT));
        Path target = base;
        int suffix = 2;
        while (Files.exists(target)) {
            target = outputDir.resolve(base.getFileName() + "_" + suffix++);
        }
        Files.createDirectories(target);
        return target;
    }

    private ObjectNode buildReportJson(ReportData report, List<KnowledgeRetrievalEvalCase> cases) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("eval_name", "企业知识库检索评测");
        root.put("evaluation_layer", "rag-service");
        root.put("benchmark_version", cases.get(0).getBenchmarkVersion());
        root.put("split", options.split);
        root.put("case_file", options.caseFile.toAbsolutePath().toString());
        root.put("endpoint", options.endpoint);
        root.put("knowledge_base_id", options.knowledgeBaseId);
        root.put("generated_at", LocalDateTime.now().toString());
        root.set("health", healthJson(report.health));
        root.set("metrics", metricsJson(report.results, cases.size(), report.health.healthy));
        root.set("failures", failureJson(report.results));
        ArrayNode resultNodes = root.putArray("cases");
        report.results.forEach(result -> resultNodes.add(result.json));
        return root;
    }

    private ObjectNode healthJson(HealthResult health) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("status", health.healthy ? "healthy" : "unhealthy");
        if (health.statusCode == null) {
            node.putNull("http_status");
        } else {
            node.put("http_status", health.statusCode);
        }
        if (health.body == null) {
            node.put("body", health.rawBody == null ? "" : health.rawBody);
        } else {
            node.set("body", health.body);
        }
        node.put("latency_ms", health.latencyMs);
        if (health.error == null) {
            node.putNull("error");
        } else {
            node.put("error", health.error);
        }
        return node;
    }

    /** 汇总 Recall@5、Hit@1、错误数和延迟分位数。 */
    private ObjectNode metricsJson(List<KnowledgeRetrievalEvalScorer.ScoreResult> results, int caseCount,
        boolean executed) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("case_count", caseCount);
        node.put("evaluated_case_count", executed ? results.size() : 0);
        if (!executed) {
            node.putNull("recall_at_5");
            node.putNull("evidence_recall_at_5");
            node.putNull("hit_at_1");
            node.putNull("average_latency_ms");
        } else {
            node.put("recall_at_5", average(results, Metric.RECALL));
            node.put("evidence_recall_at_5", average(results, Metric.EVIDENCE_RECALL));
            node.put("hit_at_1", averageHitAt1(results));
            node.put("average_latency_ms", averageLatency(results));
        }
        node.put("error_count", results.stream().mapToInt(result -> result.failed ? 1 : 0).sum());
        node.set("latency_ms", latencyJson(results));
        return node;
    }

    private double average(List<KnowledgeRetrievalEvalScorer.ScoreResult> results, Metric metric) {
        if (results.isEmpty()) {
            return 0.0D;
        }
        double total = results.stream().mapToDouble(result -> metric.value(result)).sum();
        return round(total / results.size());
    }

    private double averageHitAt1(List<KnowledgeRetrievalEvalScorer.ScoreResult> results) {
        return results.isEmpty() ? 0.0D : round(results.stream()
            .mapToDouble(result -> result.json.path("hit_at_1").asDouble()).average().orElse(0.0D));
    }

    private double averageLatency(List<KnowledgeRetrievalEvalScorer.ScoreResult> results) {
        return results.isEmpty() ? 0.0D
            : round(results.stream().mapToLong(result -> result.latencyMs).average().orElse(0.0D));
    }

    private ObjectNode latencyJson(List<KnowledgeRetrievalEvalScorer.ScoreResult> results) {
        List<Long> values = results.stream().map(result -> result.latencyMs).sorted().toList();
        ObjectNode node = objectMapper.createObjectNode();
        node.put("p50", percentile(values, 0.50D));
        node.put("p95", percentile(values, 0.95D));
        node.put("p99", percentile(values, 0.99D));
        node.put("max", values.isEmpty() ? 0.0D : values.get(values.size() - 1));
        return node;
    }

    private double percentile(List<Long> values, double position) {
        if (values.isEmpty()) {
            return 0.0D;
        }
        int index = (int) Math.ceil(values.size() * position) - 1;
        return values.get(Math.max(0, Math.min(index, values.size() - 1)));
    }

    private ArrayNode failureJson(List<KnowledgeRetrievalEvalScorer.ScoreResult> results) {
        ArrayNode failures = objectMapper.createArrayNode();
        results.stream()
            .filter(result -> result.recallAt5 < 1.0D || result.evidenceRecallAt5 < 1.0D)
            .forEach(result -> failures.add(result.json));
        return failures;
    }

    private void writeCaseResults(Path path, List<KnowledgeRetrievalEvalScorer.ScoreResult> results)
        throws IOException {
        List<String> lines = results.stream().map(result -> result.json.toString()).toList();
        Files.write(path, lines, StandardCharsets.UTF_8);
    }

    /** 把报告摘要渲染为与 Python 评测一致的人工阅读格式。 */
    private String renderMarkdown(ObjectNode report) {
        JsonNode metrics = report.path("metrics");
        StringBuilder text = new StringBuilder();
        text.append("# 企业知识库检索评测\n\n");
        text.append("- 数据划分：").append(report.path("split").asText()).append("\n");
        text.append("- Case：").append(metrics.path("case_count").asInt()).append("，实际执行：")
            .append(metrics.path("evaluated_case_count").asInt()).append("\n");
        text.append("- 文档 Recall@5：").append(percent(metrics.get("recall_at_5"))).append("\n");
        text.append("- Evidence Recall@5：").append(percent(metrics.get("evidence_recall_at_5"))).append("\n");
        text.append("- Hit@1：").append(percent(metrics.get("hit_at_1"))).append("\n");
        text.append("- 平均延迟：").append(metrics.path("average_latency_ms").asText("不适用"))
            .append(" ms\n");
        text.append("- 检索错误：").append(metrics.path("error_count").asInt()).append("\n\n");
        text.append("## 口径说明\n\n");
        text.append("- 文档 Recall@5 按返回结果中的唯一 documentId 去重。\n");
        text.append("- Evidence Recall@5 只把 relevance_judgments 中 grade=3 的章节作为必须召回"
            + "证据。\n");
        text.append("- 评测直接调用 rag-service，不代表完整 Agent 的工具决策能力。\n");
        return text.toString();
    }

    private String percent(JsonNode value) {
        return value == null || value.isNull() ? "不适用" : String.format("%.2f%%", value.asDouble() * 100);
    }

    private static long elapsedMillis(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000L;
    }

    private static double round(double value) {
        return Math.round(value * 1_000_000D) / 1_000_000D;
    }

    private static String message(Exception exception) {
        return exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
    }

    private enum Metric {
        RECALL {
            @Override
            double value(KnowledgeRetrievalEvalScorer.ScoreResult result) {
                return result.recallAt5;
            }
        },
        EVIDENCE_RECALL {
            @Override
            double value(KnowledgeRetrievalEvalScorer.ScoreResult result) {
                return result.evidenceRecallAt5;
            }
        };

        abstract double value(KnowledgeRetrievalEvalScorer.ScoreResult result);
    }

    private static class HttpResult {

        private final int statusCode;
        private final JsonNode body;
        private final String rawBody;

        private HttpResult(int statusCode, JsonNode body, String rawBody) {
            this.statusCode = statusCode;
            this.body = body;
            this.rawBody = rawBody;
        }
    }

    private static class HealthResult {

        private final boolean healthy;
        private final Integer statusCode;
        private final JsonNode body;
        private final String rawBody;
        private final long latencyMs;
        private final String error;

        private HealthResult(boolean healthy, Integer statusCode, JsonNode body, String rawBody,
            long latencyMs, String error) {
            this.healthy = healthy;
            this.statusCode = statusCode;
            this.body = body;
            this.rawBody = rawBody;
            this.latencyMs = latencyMs;
            this.error = error;
        }
    }

    private static class ReportData {

        private final HealthResult health;
        private final List<KnowledgeRetrievalEvalScorer.ScoreResult> results;

        private ReportData(HealthResult health, List<KnowledgeRetrievalEvalScorer.ScoreResult> results) {
            this.health = Objects.requireNonNull(health);
            this.results = List.copyOf(results);
        }
    }
}
