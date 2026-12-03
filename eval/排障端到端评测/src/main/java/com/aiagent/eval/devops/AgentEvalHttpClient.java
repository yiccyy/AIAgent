package com.aiagent.eval.devops;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 通过 Agent 真实 HTTP/SSE 接口执行评测用例。 */
public final class AgentEvalHttpClient {

    /** 终态落库存在短暂延迟，评测最多等待这段时间，避免无限等待拖住全量执行。 */
    private static final Duration TRACE_READ_TIMEOUT = Duration.ofMinutes(2);
    private static final Duration TRACE_READ_INTERVAL = Duration.ofMillis(500);

    private final URI baseUri;
    private final String tenantId;
    private final String userId;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public AgentEvalHttpClient(String baseUrl, String tenantId, String userId, ObjectMapper objectMapper) {
        this.baseUri = URI.create(baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl);
        this.tenantId = tenantId;
        this.userId = userId;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        this.objectMapper = objectMapper;
    }

    /** 创建一次会话并顺序执行首轮及补充信息，保留多轮最终答案用于评分。 */
    public EvalTrace runCase(AgentEvalCase caseData) throws IOException, InterruptedException {
        String conversationId = createConversation(caseData.getCaseId());
        List<EvalTrace.ToolCall> tools = new ArrayList<>();
        List<EvalTrace.ModelCall> modelCalls = new ArrayList<>();
        List<EvalTrace.Evidence> evidences = new ArrayList<>();
        List<EvalTrace.AnswerClaim> claims = new ArrayList<>();
        List<String> turnTexts = new ArrayList<>();
        List<EvalTrace.TurnObservation> turnObservations = new ArrayList<>();
        Long previousAssistantMessageId = null;
        String finalAnswer = "";
        String taskId = "";
        String status = "FAILED";
        String outcome = "";
        String errorCode = "";
        String errorMessage = "";
        List<String> inputs = new ArrayList<>();
        inputs.add(caseData.getUserInput());
        inputs.addAll(caseData.getFollowUpInputs());
        for (String input : inputs) {
            TurnResult turn = runTurn(conversationId, input, previousAssistantMessageId);
            taskId = turn.taskId();
            status = turn.status();
            EvalTrace trace = getTraceUntilReady(taskId, turn);
            previousAssistantMessageId = resolveAssistantMessageId(conversationId, turn, trace);
            String authoritativeAnswer = resolveAnswer(turn, trace);
            turnTexts.add(authoritativeAnswer);
            finalAnswer = authoritativeAnswer;
            status = resolveStatus(turn, trace);
            modelCalls.addAll(trace.getModelCalls());
            tools.addAll(trace.getToolCalls());
            evidences.addAll(trace.getEvidences());
            claims.addAll(trace.getAnswerClaims());
            outcome = trace.getOutcome();
            errorCode = trace.getErrorCode();
            errorMessage = trace.getErrorMessage();
            turnObservations.add(new EvalTrace.TurnObservation(taskId,
                turn.firstTokenDurationMs(), turn.totalDurationMs()));
            if (!"COMPLETED".equalsIgnoreCase(status)) {
                // 首轮已经失败时没有合法的上一条助手消息，
                // 继续发送补充信息只会制造次生错误。
                break;
            }
        }
        return new EvalTrace(taskId, status, outcome, finalAnswer, errorCode, errorMessage,
            distinctModelCalls(modelCalls), distinctTools(tools), distinctEvidences(evidences),
            distinctClaims(claims), turnTexts, turnObservations);
    }

    /** 使用数据库追踪中的终态结果兜底，避免 SSE 丢失结束事件造成质量评分误判。 */
    private String resolveAnswer(TurnResult turn, EvalTrace trace) {
        if (isTerminalStatus(trace.getStatus()) && !trace.getFinalAnswer().isBlank()) {
            return trace.getFinalAnswer();
        }
        return turn.answer();
    }

    /** 任务已进入数据库终态时，以权威任务状态覆盖 SSE 的默认失败状态。 */
    private String resolveStatus(TurnResult turn, EvalTrace trace) {
        return isTerminalStatus(trace.getStatus()) ? trace.getStatus() : turn.status();
    }

    /** 只把数据库中的最终状态视为执行终态，避免 RUNNING 快照覆盖 SSE 的正常结果。 */
    private boolean isTerminalStatus(String status) {
        return "COMPLETED".equalsIgnoreCase(status) || "FAILED".equalsIgnoreCase(status)
            || "CANCELLED".equalsIgnoreCase(status) || "INTERRUPTED".equalsIgnoreCase(status);
    }

    /**
     * 等待任务追踪进入可评分状态。
     *
     * <p>执行步骤：1、先立即读取，减少正常 Case 延迟；2、终态但答案为空时短暂轮询；
     * 3、达到截止时间后返回最后快照。这样可以覆盖事务提交晚于 SSE 返回的情况，
     * 同时用有界等待保护全量评测耗时。</p>
     */
    private EvalTrace getTraceUntilReady(String taskId, TurnResult turn)
        throws IOException, InterruptedException {
        Instant deadline = Instant.now().plus(TRACE_READ_TIMEOUT);
        EvalTrace latest = getTrace(taskId);
        while (!isTraceReady(turn, latest) && Instant.now().isBefore(deadline)) {
            Thread.sleep(TRACE_READ_INTERVAL.toMillis());
            latest = getTrace(taskId);
        }
        return latest;
    }

    /** 只有终态和持久化的最终回答同时具备时，才认为追踪快照可以评分。 */
    private boolean isTraceReady(TurnResult turn, EvalTrace trace) {
        if (!isTerminalStatus(trace.getStatus())) {
            return false;
        }
        if (!trace.getFinalAnswer().isBlank()) {
            return true;
        }
        if (!trace.getErrorCode().isBlank()) {
            return true;
        }
        return !"COMPLETED".equalsIgnoreCase(turn.status()) && !turn.answer().isBlank();
    }

    /** 检查 Agent 服务是否可访问，用于区分环境故障和 Agent 质量失败。 */
    public void checkHealth(String healthPath) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(baseUri.resolve(healthPath)).timeout(Duration.ofSeconds(10)).GET()
            .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("Agent 健康检查失败: HTTP " + response.statusCode());
        }
    }

    private String createConversation(String title) throws IOException, InterruptedException {
        HttpRequest request = baseRequest("/api/v1/conversations", "{}").header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{}")).build();
        JsonNode node = sendJson(request, 201);
        String id = node.path("id").asText("");
        if (id.isBlank()) {
            throw new IOException("创建评测会话未返回 id: " + title);
        }
        return id;
    }

    private TurnResult runTurn(String conversationId, String content, Long previousAssistantMessageId)
        throws IOException, InterruptedException {
        String body = "{\"content\":" + quote(content)
            + (previousAssistantMessageId == null
                ? "" : ",\"previousAssistantMessageId\":" + previousAssistantMessageId)
            + "}";
        long startedNanos = System.nanoTime();
        String taskId = submitTask(conversationId, body);
        HttpRequest request = baseRequest("/api/v1/tasks/" + taskId + "/events", "")
            .header("Accept", "text/event-stream").GET().build();
        HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            String errorBody = new String(response.body().readAllBytes(), StandardCharsets.UTF_8);
            throw new IOException("读取评测任务事件失败: HTTP " + response.statusCode() + " " + errorBody);
        }
        try (InputStream stream = response.body()) {
            return parseSse(stream, taskId, startedNanos);
        }
    }

    /** 1、使用独立 JSON 接口提交任务；2、由任务 ID 连接事件流。 */
    private String submitTask(String conversationId, String body) throws IOException, InterruptedException {
        String path = "/api/v1/conversations/" + conversationId + "/tasks/submit";
        HttpRequest request = baseRequest(path, body).header("Content-Type", "application/json")
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        JsonNode response = sendJson(request, 201);
        String taskId = response.path("taskId").asText("");
        if (taskId.isBlank()) {
            throw new IOException("创建评测任务未返回 taskId");
        }
        return taskId;
    }

    /** 任务提前结束时 SSE 只返回最终事件。
     * 从持久化消息补取下一轮所需的助手消息 ID。 */
    private Long resolveAssistantMessageId(String conversationId, TurnResult turn, EvalTrace trace)
        throws IOException, InterruptedException {
        if (turn.assistantMessageId() != null) {
            return turn.assistantMessageId();
        }
        if (!"COMPLETED".equalsIgnoreCase(trace.getStatus())) {
            return null;
        }
        Long afterId = null;
        while (true) {
            String path = "/api/v1/conversations/" + conversationId + "/messages?limit=200"
                + (afterId == null ? "" : "&afterId=" + afterId);
            JsonNode messages = sendJson(baseRequest(path, "").GET().build(), 200);
            for (JsonNode message : messages) {
                if (turn.taskId().equals(message.path("taskId").asText())
                    && "ASSISTANT".equals(message.path("role").asText())) {
                    return message.path("id").asLong();
                }
                afterId = message.path("id").asLong();
            }
            if (messages.size() < 200) {
                throw new IOException("已完成的评测任务缺少助手消息: " + turn.taskId());
            }
        }
    }

    private EvalTrace getTrace(String taskId) throws IOException, InterruptedException {
        HttpRequest request = baseRequest("/internal/eval/tasks/" + taskId + "/trace", "").GET().build();
        JsonNode node = sendJson(request, 200);
        List<EvalTrace.ModelCall> modelCalls = new ArrayList<>();
        for (JsonNode item : node.path("modelCalls")) {
            modelCalls.add(new EvalTrace.ModelCall(node.path("taskId").asText(taskId),
                item.path("modelRequestNumber").asInt(), item.path("usageSource").asText(""),
                nullableInteger(item.path("promptTokens")), nullableInteger(item.path("completionTokens")),
                nullableInteger(item.path("totalTokens")), nullableLong(item.path("firstTokenDurationMs")),
                item.path("durationMs").asLong(), item.path("status").asText(""),
                item.path("errorType").asText("")));
        }
        List<EvalTrace.ToolCall> tools = new ArrayList<>();
        for (JsonNode item : node.path("toolCalls")) {
            tools.add(new EvalTrace.ToolCall(item.path("id").isNumber() ? item.path("id").asLong() : null,
                item.path("toolCallId").asText(""), item.path("toolName").asText(""),
                item.path("argumentsJson").asText("{}"), item.path("resultSentToModel").asText(""),
                item.path("status").asText(""), item.path("errorType").asText(""),
                item.path("errorMessage").asText(""), item.path("attempts").asInt(),
                nullableLong(item.path("durationMillis"))));
        }
        List<EvalTrace.Evidence> evidences = new ArrayList<>();
        for (JsonNode item : node.path("evidences")) {
            evidences.add(new EvalTrace.Evidence(item.path("id").asLong(), item.path("toolExecutionId").asLong(),
                item.path("summary").asText("")));
        }
        List<EvalTrace.AnswerClaim> claims = new ArrayList<>();
        for (JsonNode item : node.path("answerClaims")) {
            List<Long> ids = new ArrayList<>();
            for (JsonNode id : item.path("evidenceIds")) {
                if (id.canConvertToLong()) { ids.add(id.asLong()); }
            }
            claims.add(new EvalTrace.AnswerClaim(item.path("type").asText(""), item.path("text").asText(""), ids));
        }
        return new EvalTrace(node.path("taskId").asText(taskId), node.path("status").asText(""),
            node.path("outcome").asText(""), node.path("finalAnswer").asText(""),
            node.path("errorCode").asText(""), node.path("errorMessage").asText(""),
            modelCalls, tools, evidences, claims, List.of(), List.of());
    }

    /** 调用 Agent 已配置的同一模型完成语义 Judge，失败时由上层降级为 Judge failed。 */
    public JudgeResult judge(AgentEvalCase caseData, EvalTrace trace, RuleScore ruleScore)
        throws IOException, InterruptedException {
        String prompt = "请评估下面的排障回答，只输出 JSON："
            + "{score:0到1的数字,pass:true或false,strengths:[字符串],issues:[字符串],"
            + "evidence_assessment:字符串,reasoning_summary:字符串}。"
            + "根因必须有真实工具证据支持。\nCase=" + caseData.getTitle()
            + "\nGround Truth=" + caseData.getJudgeRubric()
            + "\n规则分=" + ruleScore.getScore() + ",规则通过=" + ruleScore.isPassed()
            + "\n工具与结果=" + compactTools(trace)
            + "\n最终回答=" + trace.getFinalAnswer();
        HttpRequest request = baseRequest("/internal/eval/judge", prompt).header("Content-Type", "text/plain")
            .POST(HttpRequest.BodyPublishers.ofString(prompt)).build();
        JsonNode response = sendJson(request, 200);
        String raw = response.path("content").asText("");
        return parseJudge(raw);
    }

    private String compactTools(EvalTrace trace) {
        String value = trace.getToolCalls().stream().map(item -> item.getToolName() + "="
            + item.getResultSentToModel()).reduce("", (a, b) -> a + "\n" + b);
        return value.length() <= 12000 ? value : value.substring(0, 12000);
    }

    private JudgeResult parseJudge(String raw) {
        try {
            int start = raw.indexOf('{');
            int end = raw.lastIndexOf('}');
            JsonNode node = objectMapper.readTree(start >= 0 && end > start ? raw.substring(start, end + 1) : raw);
            List<String> strengths = textValues(node.path("strengths"));
            List<String> issues = textValues(node.path("issues"));
            Double score = node.path("score").isNumber() ? node.path("score").asDouble() : null;
            Boolean passed = node.path("pass").isBoolean() ? node.path("pass").asBoolean() : null;
            return new JudgeResult("success", score, passed, strengths, issues,
                node.path("evidence_assessment").asText(""), node.path("reasoning_summary").asText(""), raw);
        } catch (RuntimeException exception) {
            return JudgeResult.failed("Judge 返回不是合法 JSON: " + exception.getMessage());
        }
    }

    private List<String> textValues(JsonNode values) {
        List<String> result = new ArrayList<>();
        for (JsonNode value : values) {
            if (value.isTextual()) { result.add(value.asText()); }
        }
        return result;
    }

    private TurnResult parseSse(InputStream stream, String taskId, long startedNanos) throws IOException {
        SseAccumulator accumulator = new SseAccumulator();
        accumulator.taskId = taskId;
        StringBuilder data = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) {
                    consumeSseData(data, accumulator, startedNanos);
                    data.setLength(0);
                } else if (line.startsWith("data:")) {
                    if (data.length() > 0) { data.append('\n'); }
                    data.append(line.substring(5).trim());
                }
            }
        }
        consumeSseData(data, accumulator, startedNanos);
        return accumulator.toResult(elapsedMillis(startedNanos));
    }

    /** 消费一条完整 SSE 事件，并在首个非空文本到达时记录用户侧 TTFT。 */
    private void consumeSseData(StringBuilder data, SseAccumulator accumulator,
        long startedNanos) throws IOException {
        if (data.isEmpty()) { return; }
        JsonNode event = objectMapper.readTree(data.toString());
        String type = event.path("type").asText("");
        accumulator.taskId = event.path("taskId").asText(accumulator.taskId);
        if (event.path("assistantMessageId").canConvertToLong()) {
            accumulator.assistantMessageId = event.path("assistantMessageId").asLong();
        }
        if ("CONTENT_DELTA".equals(type)) {
            String content = event.path("content").asText("");
            accumulator.answer.append(content);
            if (!content.isEmpty() && accumulator.firstTokenDurationMs == null) {
                accumulator.firstTokenDurationMs = elapsedMillis(startedNanos);
            }
        } else if ("TASK_COMPLETED".equals(type)) {
            accumulator.status = "COMPLETED";
            String answer = event.path("answer").asText("");
            if (!answer.isBlank()) {
                accumulator.answer.setLength(0);
                accumulator.answer.append(answer);
            }
        } else if ("TASK_FAILED".equals(type)) {
            accumulator.status = "FAILED";
        }
    }

    private long elapsedMillis(long startedNanos) {
        return Math.max(0, (System.nanoTime() - startedNanos) / 1_000_000L);
    }

    private Integer nullableInteger(JsonNode node) {
        return node.isNumber() ? node.asInt() : null;
    }

    private Long nullableLong(JsonNode node) {
        return node.isNumber() ? node.asLong() : null;
    }

    private JsonNode sendJson(HttpRequest request, int expectedStatus) throws IOException, InterruptedException {
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != expectedStatus) {
            throw new IOException("评测接口返回异常: HTTP " + response.statusCode() + " " + response.body());
        }
        return objectMapper.readTree(response.body());
    }

    private HttpRequest.Builder baseRequest(String path, String ignoredBody) {
        return HttpRequest.newBuilder(baseUri.resolve(path)).timeout(Duration.ofMinutes(5))
            .header("X-Tenant-Id", tenantId).header("X-User-Id", userId);
    }

    private String quote(String value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("评测输入无法编码", exception);
        }
    }

    private List<EvalTrace.ToolCall> distinctTools(List<EvalTrace.ToolCall> values) {
        Set<String> seen = new HashSet<>();
        return values.stream().filter(item -> seen.add(item.getId() + ":" + item.getToolCallId())).toList();
    }

    private List<EvalTrace.ModelCall> distinctModelCalls(List<EvalTrace.ModelCall> values) {
        Set<String> seen = new HashSet<>();
        return values.stream().filter(item -> seen.add(
            item.getTaskId() + ":" + item.getModelRequestNumber())).toList();
    }

    private List<EvalTrace.Evidence> distinctEvidences(List<EvalTrace.Evidence> values) {
        Set<Long> seen = new HashSet<>();
        return values.stream().filter(item -> seen.add(item.getId())).toList();
    }

    private List<EvalTrace.AnswerClaim> distinctClaims(List<EvalTrace.AnswerClaim> values) {
        Set<String> seen = new HashSet<>();
        return values.stream().filter(item -> seen.add(item.getType() + ":" + item.getText())).toList();
    }

    /** 一轮 SSE 任务的终态摘要。 */
    private static final class TurnResult {
        private final String taskId;
        private final Long assistantMessageId;
        private final String answer;
        private final String status;
        private final Long firstTokenDurationMs;
        private final long totalDurationMs;

        private TurnResult(String taskId, Long assistantMessageId, String answer, String status,
            Long firstTokenDurationMs, long totalDurationMs) {
            this.taskId = taskId;
            this.assistantMessageId = assistantMessageId;
            this.answer = answer;
            this.status = status;
            this.firstTokenDurationMs = firstTokenDurationMs;
            this.totalDurationMs = totalDurationMs;
        }

        private String taskId() { return taskId; }
        private Long assistantMessageId() { return assistantMessageId; }
        private String answer() { return answer; }
        private String status() { return status; }
        private Long firstTokenDurationMs() { return firstTokenDurationMs; }
        private long totalDurationMs() { return totalDurationMs; }
    }

    /** 流式读取期间累计必要字段，避免把完整 SSE 正文再次复制到内存。 */
    private static final class SseAccumulator {
        private String taskId = "";
        private Long assistantMessageId;
        private final StringBuilder answer = new StringBuilder();
        private String status = "FAILED";
        private Long firstTokenDurationMs;

        private TurnResult toResult(long totalDurationMs) {
            return new TurnResult(taskId, assistantMessageId, answer.toString(), status,
                firstTokenDurationMs, totalDurationMs);
        }
    }
}
