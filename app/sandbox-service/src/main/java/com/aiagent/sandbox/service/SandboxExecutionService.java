package com.aiagent.sandbox.service;

import com.aiagent.sandbox.api.SandboxExecutionRequest;
import com.aiagent.sandbox.config.properties.AppProperties.ExecutionLimitProperties;
import com.aiagent.sandbox.domain.SandboxExecution;
import com.aiagent.sandbox.domain.SandboxExecutionStatus;
import com.aiagent.sandbox.repository.SandboxExecutionRepository;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** 沙箱任务应用服务，负责请求边界校验、幂等创建、查询和取消。 */
@Service
public class SandboxExecutionService {

    private static final String RESOURCE_NAME_PREFIX = "aiagent-sandbox-";

    private final SandboxExecutionRepository repository;
    private final SandboxRequestHasher requestHasher;
    private final ExecutionLimitProperties executionLimitProperties;
    private final Clock clock;

    public SandboxExecutionService(SandboxExecutionRepository repository, SandboxRequestHasher requestHasher,
        ExecutionLimitProperties executionLimitProperties, Clock clock) {
        this.repository = repository;
        this.requestHasher = requestHasher;
        this.executionLimitProperties = executionLimitProperties;
        this.clock = clock;
    }

    /**
     * 执行步骤：1、校验资源边界；2、构造稳定请求摘要；3、原子创建或读取幂等任务。
     */
    public SandboxExecution create(SandboxExecutionRequest request) {
        validateExecutionLimits(request);
        SandboxExecution candidate = new SandboxExecution();
        String executionId = UUID.randomUUID().toString();
        candidate.setExecutionId(executionId);
        candidate.setTenantId(request.getTenantId());
        candidate.setIdempotencyKey(request.getIdempotencyKey());
        candidate.setRequestHash(requestHasher.calculate(request));
        candidate.setLanguage(request.getLanguage());
        candidate.setSourceCode(request.getSourceCode());
        candidate.setTimeoutSeconds(request.getTimeoutSeconds());
        candidate.setStatus(SandboxExecutionStatus.PENDING);
        candidate.setRuntimeResourceName(RESOURCE_NAME_PREFIX + executionId.replace("-", ""));
        candidate.setCreatedAt(clock.instant());
        SandboxExecution stored = repository.createOrGet(candidate);
        if (!candidate.getRequestHash().equals(stored.getRequestHash())) {
            throw new IdempotencyConflictException();
        }
        return stored;
    }

    public SandboxExecution findRequired(String executionId) {
        return repository.findById(executionId).orElseThrow(() ->
            new IllegalArgumentException("沙箱任务不存在: " + executionId));
    }

    public SandboxExecution cancel(String executionId) {
        return repository.requestCancel(executionId);
    }

    /** 同时限制代码字节数和运行时长，避免 Unicode 字符绕过字符串长度限制。 */
    private void validateExecutionLimits(SandboxExecutionRequest request) {
        int sourceBytes = request.getSourceCode().getBytes(StandardCharsets.UTF_8).length;
        if (sourceBytes > executionLimitProperties.getMaximumSourceBytes()) {
            throw new IllegalArgumentException("脚本内容超过允许的最大字节数");
        }
        if (request.getTimeoutSeconds() > executionLimitProperties.getMaximumTimeoutSeconds()) {
            throw new IllegalArgumentException("脚本超时时间超过服务端允许上限");
        }
    }
}
