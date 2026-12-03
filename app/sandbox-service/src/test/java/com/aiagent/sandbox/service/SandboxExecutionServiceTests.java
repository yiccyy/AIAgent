package com.aiagent.sandbox.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.aiagent.sandbox.api.SandboxExecutionRequest;
import com.aiagent.sandbox.config.properties.AppProperties.ExecutionLimitProperties;
import com.aiagent.sandbox.domain.SandboxExecution;
import com.aiagent.sandbox.domain.SandboxExecutionStatus;
import com.aiagent.sandbox.domain.SandboxLanguage;
import com.aiagent.sandbox.repository.SandboxExecutionRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 验证沙箱任务创建时的幂等和资源边界。 */
class SandboxExecutionServiceTests {

    private SandboxExecutionRepository repository;
    private SandboxRequestHasher requestHasher;
    private ExecutionLimitProperties properties;
    private SandboxExecutionService service;

    @BeforeEach
    void setUp() {
        repository = mock(SandboxExecutionRepository.class);
        requestHasher = new SandboxRequestHasher();
        properties = new ExecutionLimitProperties();
        Clock clock = Clock.fixed(Instant.parse("2026-09-23T00:00:00Z"), ZoneOffset.UTC);
        service = new SandboxExecutionService(repository, requestHasher, properties, clock);
    }

    @Test
    void shouldCreatePendingExecutionWithStableRuntimeResourceName() {
        when(repository.createOrGet(any())).thenAnswer(invocation -> invocation.getArgument(0));

        SandboxExecution execution = service.create(request("print('ok')", "task-1:call-1"));

        assertThat(execution.getStatus()).isEqualTo(SandboxExecutionStatus.PENDING);
        assertThat(execution.getRuntimeResourceName()).startsWith("aiagent-sandbox-");
        assertThat(execution.getRequestHash()).hasSize(64);
        assertThat(execution.getCreatedAt()).isEqualTo(Instant.parse("2026-09-23T00:00:00Z"));
    }

    @Test
    void shouldReturnExistingExecutionWhenIdempotentRequestMatches() {
        SandboxExecutionRequest request = request("print('ok')", "task-1:call-1");
        SandboxExecution existing = new SandboxExecution();
        existing.setExecutionId("existing-id");
        existing.setRequestHash(requestHasher.calculate(request));
        when(repository.createOrGet(any())).thenReturn(existing);

        SandboxExecution execution = service.create(request);

        assertThat(execution.getExecutionId()).isEqualTo("existing-id");
    }

    @Test
    void shouldRejectSameIdempotencyKeyWithDifferentRequest() {
        SandboxExecution existing = new SandboxExecution();
        existing.setRequestHash("different-hash");
        when(repository.createOrGet(any())).thenReturn(existing);

        assertThatThrownBy(() -> service.create(request("print('new')", "task-1:call-1")))
            .isInstanceOf(IdempotencyConflictException.class);
    }

    @Test
    void shouldRejectSourceLargerThanByteLimit() {
        properties.setMaximumSourceBytes(4);

        assertThatThrownBy(() -> service.create(request("中文", "task-1:call-1")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("最大字节数");
    }

    private SandboxExecutionRequest request(String sourceCode, String idempotencyKey) {
        SandboxExecutionRequest request = new SandboxExecutionRequest();
        request.setTenantId("tenant-1");
        request.setIdempotencyKey(idempotencyKey);
        request.setLanguage(SandboxLanguage.PYTHON);
        request.setSourceCode(sourceCode);
        request.setTimeoutSeconds(10);
        return request;
    }
}
