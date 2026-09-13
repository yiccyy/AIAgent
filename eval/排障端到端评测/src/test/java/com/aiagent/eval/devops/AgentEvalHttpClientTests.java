package com.aiagent.eval.devops;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

/** 验证 SSE 缺少终态事件时，Eval 能使用权威任务追踪结果继续评分。 */
class AgentEvalHttpClientTests {

    @Test
    void shouldUseTraceResultWhenSseMissesTerminalEvent() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger traceRequests = new AtomicInteger();
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            int status = 200;
            String contentType = "application/json";
            String response;
            if ("/api/v1/conversations".equals(path)) {
                status = 201;
                response = "{\"id\":\"conversation-1\"}";
            } else if (path.endsWith("/tasks")) {
                contentType = "text/event-stream";
                response = "data: {\"type\":\"TASK_STARTED\",\"taskId\":\"task-1\"}\n\n";
            } else if ("/internal/eval/tasks/task-1/trace".equals(path)) {
                if (traceRequests.incrementAndGet() == 1) {
                    response = "{\"taskId\":\"task-1\",\"status\":\"FAILED\","
                        + "\"outcome\":\"\",\"finalAnswer\":\"\","
                        + "\"toolCalls\":[],\"evidences\":[],\"answerClaims\":[]}";
                } else {
                    response = "{\"taskId\":\"task-1\",\"status\":\"COMPLETED\","
                        + "\"outcome\":\"RESOLVED\",\"finalAnswer\":\"权威最终答案\","
                        + "\"toolCalls\":[],\"evidences\":[],\"answerClaims\":[]}";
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
            assertThat(trace.getOutcome()).isEqualTo("RESOLVED");
            assertThat(trace.getFinalAnswer()).isEqualTo("权威最终答案");
            assertThat(trace.getTurnTexts()).containsExactly("权威最终答案");
        } finally {
            server.stop(0);
        }
    }
}
