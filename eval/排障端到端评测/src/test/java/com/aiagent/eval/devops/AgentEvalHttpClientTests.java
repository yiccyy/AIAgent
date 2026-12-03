package com.aiagent.eval.devops;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

/** 验证 SSE 缺少终态事件时，Eval 能使用权威任务追踪结果继续评分。 */
class AgentEvalHttpClientTests {

    @Test
    void shouldUseTraceResultWhenSseMissesTerminalEvent() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger traceRequests = new AtomicInteger();
        AtomicInteger submitRequests = new AtomicInteger();
        AtomicInteger eventRequests = new AtomicInteger();
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            int status = 200;
            String contentType = "application/json";
            String response;
            if ("/api/v1/conversations".equals(path)) {
                status = 201;
                response = "{\"id\":\"conversation-1\"}";
            } else if (path.endsWith("/tasks/submit")) {
                submitRequests.incrementAndGet();
                status = 201;
                response = "{\"taskId\":\"task-1\"}";
            } else if ("/api/v1/tasks/task-1/events".equals(path)) {
                eventRequests.incrementAndGet();
                contentType = "text/event-stream";
                response = "data: {\"type\":\"TASK_STARTED\",\"taskId\":\"task-1\"}\n\n"
                    + "data: {\"type\":\"CONTENT_DELTA\",\"taskId\":\"task-1\","
                    + "\"content\":\"处理中\"}\n\n"
                    + "data: {\"type\":\"TASK_COMPLETED\",\"taskId\":\"task-1\","
                    + "\"answer\":\"SSE 答案\"}\n\n";
            } else if ("/api/v1/conversations/conversation-1/messages".equals(path)) {
                response = "[{\"id\":2,\"taskId\":\"task-1\",\"role\":\"ASSISTANT\"}]";
            } else if ("/internal/eval/tasks/task-1/trace".equals(path)) {
                if (traceRequests.incrementAndGet() == 1) {
                    response = "{\"taskId\":\"task-1\",\"status\":\"FAILED\","
                        + "\"outcome\":\"\",\"finalAnswer\":\"\","
                        + observationJson() + "}";
                } else {
                    response = "{\"taskId\":\"task-1\",\"status\":\"COMPLETED\","
                        + "\"outcome\":\"RESOLVED\",\"finalAnswer\":\"权威最终答案\","
                        + observationJson() + "}";
                }
            } else {
                status = 404;
                response = "{}";
            }
            byte[] body = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", contentType);
            exchange.sendResponseHeaders(status, body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();
        try {
            AgentEvalCase caseData = new AgentEvalCase();
            caseData.setCaseId("trace-fallback");
            caseData.setUserInput("请排查问题");

            AgentEvalHttpClient client = new AgentEvalHttpClient(
                "http://127.0.0.1:" + server.getAddress().getPort(), "tenant", "user", new ObjectMapper());
            EvalTrace trace = client.runCase(caseData);

            assertThat(trace.getStatus()).isEqualTo("COMPLETED");
            assertThat(submitRequests).hasValue(1);
            assertThat(eventRequests).hasValue(1);
            assertThat(trace.getOutcome()).isEqualTo("RESOLVED");
            assertThat(trace.getFinalAnswer()).isEqualTo("权威最终答案");
            assertThat(trace.getTurnTexts()).containsExactly("权威最终答案");
            assertThat(trace.getTurnObservations()).singleElement().satisfies(observation -> {
                assertThat(observation.getFirstTokenDurationMs()).isNotNull().isNotNegative();
                assertThat(observation.getTotalDurationMs()).isNotNegative();
            });
            assertThat(trace.getModelCalls()).singleElement().satisfies(call -> {
                assertThat(call.getPromptTokens()).isEqualTo(100);
                assertThat(call.getCompletionTokens()).isEqualTo(20);
            });
            assertThat(trace.getToolCalls()).singleElement().satisfies(call -> {
                assertThat(call.getDurationMillis()).isEqualTo(345L);
                assertThat(call.getAttempts()).isEqualTo(1);
            });
        } finally {
            server.stop(0);
        }
    }

    /** 首轮在订阅前结束时，仍能从持久化消息取得下一轮的上下文锚点。 */
    @Test
    void shouldContinueSecondTurnWhenFirstTaskFinishesBeforeEventSubscription() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger submitted = new AtomicInteger();
        AtomicReference<String> secondBody = new AtomicReference<>("");
        server.createContext("/", exchange -> respondMultiTurn(exchange, submitted, secondBody));
        server.start();
        try {
            AgentEvalCase caseData = new AgentEvalCase();
            caseData.setUserInput("首轮问题");
            caseData.setFollowUpInputs(List.of("继续排查"));
            AgentEvalHttpClient client = new AgentEvalHttpClient(
                "http://127.0.0.1:" + server.getAddress().getPort(), "tenant", "user", new ObjectMapper());
            EvalTrace trace = client.runCase(caseData);
            assertThat(submitted).hasValue(2);
            assertThat(secondBody.get()).contains("\"previousAssistantMessageId\":2");
            assertThat(trace.getTurnTexts()).containsExactly("完成", "完成");
        } finally {
            server.stop(0);
        }
    }

    /** 按两轮任务分别模拟提交、提前结束的 SSE、持久化消息和权威追踪。 */
    private static void respondMultiTurn(HttpExchange exchange, AtomicInteger submitted,
        AtomicReference<String> secondBody) throws IOException {
        String path = exchange.getRequestURI().getPath();
        int status = 200;
        String response;
        if ("/api/v1/conversations".equals(path)) {
            status = 201;
            response = "{\"id\":\"conversation-1\"}";
        } else if (path.endsWith("/tasks/submit")) {
            int turn = submitted.incrementAndGet();
            if (turn == 2) {
                secondBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            }
            status = 201;
            response = "{\"taskId\":\"task-" + turn + "\"}";
        } else if (path.endsWith("/events")) {
            String taskId = path.split("/")[4];
            response = "data: {\"type\":\"TASK_COMPLETED\",\"taskId\":\"" + taskId
                + "\",\"answer\":\"完成\"}\n\n";
        } else if (path.endsWith("/messages")) {
            response = "[{\"id\":2,\"taskId\":\"task-1\",\"role\":\"ASSISTANT\"},"
                + "{\"id\":4,\"taskId\":\"task-2\",\"role\":\"ASSISTANT\"}]";
        } else if (path.endsWith("/trace")) {
            String taskId = path.split("/")[4];
            response = "{\"taskId\":\"" + taskId + "\",\"status\":\"COMPLETED\","
                + "\"outcome\":\"RESOLVED\",\"finalAnswer\":\"完成\"}";
        } else {
            status = 404;
            response = "{}";
        }
        byte[] body = response.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, body.length);
        try (var output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    /** 返回同一任务的模型和工具观测字段，验证评测客户端不会丢失数据。 */
    private static String observationJson() {
        return "\"modelCalls\":[{\"modelRequestNumber\":1,\"usageSource\":\"PROVIDER\","
            + "\"promptTokens\":100,\"completionTokens\":20,\"totalTokens\":120,"
            + "\"firstTokenDurationMs\":30,\"durationMs\":200,\"status\":\"SUCCEEDED\","
            + "\"errorType\":\"\"}],"
            + "\"toolCalls\":[{\"id\":1,\"toolCallId\":\"call-1\",\"toolName\":\"query_log\","
            + "\"status\":\"SUCCEEDED\",\"attempts\":1,\"durationMillis\":345}],"
            + "\"evidences\":[],\"answerClaims\":[]";
    }
}
