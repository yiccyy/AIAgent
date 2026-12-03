package com.aiagent.mcp.client;

import com.aiagent.mcp.client.model.SandboxExecutionResponse;
import com.aiagent.mcp.config.properties.AppProperties.SandboxClientProperties;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** 沙箱服务客户端，提交幂等任务并等待其进入最终状态。 */
@Component
public class SandboxServiceClient {

    private static final String EXECUTION_PATH = "/internal/v1/sandbox-executions";

    private final RestClient restClient;
    private final SandboxClientProperties properties;

    public SandboxServiceClient(SandboxClientProperties properties) {
        this.properties = properties;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(3));
        requestFactory.setReadTimeout(properties.getRequestTimeout());
        this.restClient = RestClient.builder().baseUrl(properties.getBaseUrl())
            .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + properties.getAuthToken())
            .requestFactory(requestFactory).build();
    }

    /** 执行步骤：1、幂等提交；2、按 executionId 查询；3、只在最终状态到达后返回。 */
    public SandboxExecutionResponse execute(String idempotencyKey, String sourceCode, int timeoutSeconds) {
        SandboxExecutionResponse response = create(idempotencyKey, sourceCode, timeoutSeconds);
        long deadlineNanos = System.nanoTime() + properties.getRequestTimeout().toNanos();
        while (!response.isTerminal()) {
            if (System.nanoTime() >= deadlineNanos) {
                // 等待超时只表示 MCP 未拿到结果，不能取消仍可能成功的幂等下游操作。
                throw new SandboxExecutionTimeoutException();
            }
            waitForNextPoll(response.getExecutionId());
            response = find(response.getExecutionId());
        }
        return response;
    }

    private SandboxExecutionResponse create(String idempotencyKey, String sourceCode, int timeoutSeconds) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("tenantId", properties.getTenantId());
        request.put("idempotencyKey", idempotencyKey);
        request.put("language", "PYTHON");
        request.put("sourceCode", sourceCode);
        request.put("timeoutSeconds", timeoutSeconds);
        SandboxExecutionResponse response = restClient.post().uri(EXECUTION_PATH)
            .contentType(MediaType.APPLICATION_JSON).body(request).retrieve()
            .body(SandboxExecutionResponse.class);
        return requiredResponse(response);
    }

    private SandboxExecutionResponse find(String executionId) {
        SandboxExecutionResponse response = restClient.get().uri(EXECUTION_PATH + "/{executionId}", executionId)
            .retrieve().body(SandboxExecutionResponse.class);
        return requiredResponse(response);
    }

    private SandboxExecutionResponse requiredResponse(SandboxExecutionResponse response) {
        if (response == null || response.getExecutionId() == null || response.getStatus() == null) {
            throw new IllegalStateException("沙箱服务返回了无效响应");
        }
        return response;
    }

    private void waitForNextPoll(String executionId) {
        try {
            TimeUnit.MILLISECONDS.sleep(properties.getPollInterval().toMillis());
        } catch (InterruptedException exception) {
            // 本地等待中断后保留沙箱任务，后续请求可用原幂等键取得同一结果。
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待沙箱任务时被中断", exception);
        }
    }
}
