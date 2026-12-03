package com.aiagent.sandbox.runtime;

import com.aiagent.sandbox.config.properties.AppProperties.KubernetesRuntimeProperties;
import com.aiagent.sandbox.config.properties.AppProperties.SandboxWorkerProperties;
import com.aiagent.sandbox.domain.SandboxExecution;
import com.aiagent.sandbox.domain.SandboxExecutionStatus;
import com.aiagent.sandbox.domain.SandboxRunResult;
import io.fabric8.kubernetes.api.model.ContainerStateTerminated;
import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.DeletionPropagation;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.batch.v1.Job;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 使用确定名称的 Kubernetes Job 和一次性 Pod 执行脚本。 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "app.sandbox-runtime", name = "type", havingValue = "kubernetes")
public class KubernetesSandboxRuntime implements SandboxRuntime {

    private static final Duration CLEANUP_WAIT = Duration.ofSeconds(5);

    private final KubernetesClient client;
    private final KubernetesRuntimeProperties properties;
    private final KubernetesTaskResourceFactory resourceFactory;
    private final KubernetesResultParser resultParser;
    private final Clock clock;
    private final Duration heartbeatInterval;
    private volatile long nextAvailabilityCheckNanos;
    private volatile boolean available;

    public KubernetesSandboxRuntime(KubernetesClient client, KubernetesRuntimeProperties properties,
        KubernetesTaskResourceFactory resourceFactory, KubernetesResultParser resultParser,
        SandboxWorkerProperties workerProperties, Clock clock) {
        this.client = client;
        this.properties = properties;
        this.resourceFactory = resourceFactory;
        this.resultParser = resultParser;
        this.clock = clock;
        this.heartbeatInterval = workerProperties.getHeartbeatInterval();
    }

    @Override
    public String getName() {
        return "kubernetes";
    }

    /** K8s API 和目标命名空间可读取时才领取数据库任务。 */
    @Override
    public boolean isAvailable() {
        long now = System.nanoTime();
        if (now < nextAvailabilityCheckNanos) {
            return available;
        }
        synchronized (this) {
            if (now >= nextAvailabilityCheckNanos) {
                available = checkAvailability();
                nextAvailabilityCheckNanos = now + properties.getAvailabilityCheckInterval().toNanos();
            }
            return available;
        }
    }

    /**
     * 执行步骤：1、幂等创建或接管 Secret 与 Job；2、轮询 Pod 并续租；
     * 3、取消或超时先删除远端资源；4、解析执行镜像输出的最终结果。
     */
    @Override
    public SandboxRunResult execute(SandboxExecution execution, Runnable heartbeat,
        BooleanSupplier cancelRequested) {
        try {
            SandboxRunResult existingResult = readExistingTerminalResult(execution);
            if (existingResult != null) {
                return existingResult;
            }
            if (cancelRequested.getAsBoolean()) {
                cleanup(execution.getRuntimeResourceName());
                return cancelledResult();
            }
            if (isExpired(execution)) {
                cleanup(execution.getRuntimeResourceName());
                return timedOutResult();
            }
            ensureResources(execution);
            return waitForTerminal(execution, heartbeat, cancelRequested);
        } catch (RuntimeException exception) {
            log.warn("Kubernetes 沙箱执行结果无法确认，executionId={}",
                execution.getExecutionId(), exception);
            return unknownResult();
        }
    }

    /** 删除 Job 会级联删除 Pod，再显式删除不含所有者引用的源码 Secret。 */
    @Override
    public void cleanup(String resourceName) {
        deleteJob(resourceName);
        waitForJobDeletion(resourceName);
        client.secrets().inNamespace(properties.getNamespace())
            .withName(resourceFactory.sourceSecretName(resourceName)).delete();
    }

    private boolean checkAvailability() {
        try {
            client.batch().v1().jobs().inNamespace(properties.getNamespace())
                .withLabel(KubernetesTaskResourceFactory.TASK_LABEL, "true").list();
            return true;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private void ensureResources(SandboxExecution execution) {
        ensureSecret(execution);
        ensureJob(execution);
    }

    private void ensureSecret(SandboxExecution execution) {
        Secret desired = resourceFactory.createSourceSecret(execution);
        Secret existing = client.secrets().inNamespace(properties.getNamespace())
            .withName(desired.getMetadata().getName()).get();
        if (existing == null) {
            existing = createSecret(desired);
        }
        verifyExecution(existing.getMetadata().getLabels(), execution);
    }

    private Secret createSecret(Secret desired) {
        try {
            return client.secrets().inNamespace(properties.getNamespace()).resource(desired).create();
        } catch (KubernetesClientException exception) {
            if (exception.getCode() != 409) {
                throw exception;
            }
            return client.secrets().inNamespace(properties.getNamespace())
                .withName(desired.getMetadata().getName()).get();
        }
    }

    private void ensureJob(SandboxExecution execution) {
        Job desired = resourceFactory.createJob(execution);
        Job existing = client.batch().v1().jobs().inNamespace(properties.getNamespace())
            .withName(desired.getMetadata().getName()).get();
        if (existing == null) {
            existing = createJob(desired);
        }
        verifyExecution(existing.getMetadata().getLabels(), execution);
    }

    private Job createJob(Job desired) {
        try {
            return client.batch().v1().jobs().inNamespace(properties.getNamespace())
                .resource(desired).create();
        } catch (KubernetesClientException exception) {
            if (exception.getCode() != 409) {
                throw exception;
            }
            return client.batch().v1().jobs().inNamespace(properties.getNamespace())
                .withName(desired.getMetadata().getName()).get();
        }
    }

    private void verifyExecution(java.util.Map<String, String> labels, SandboxExecution execution) {
        String actualExecutionId = labels == null ? null
            : labels.get(KubernetesTaskResourceFactory.EXECUTION_LABEL);
        if (!execution.getExecutionId().equals(actualExecutionId)) {
            throw new IllegalStateException("确定名称的 Kubernetes 资源属于其他任务");
        }
    }

    private SandboxRunResult waitForTerminal(SandboxExecution execution, Runnable heartbeat,
        BooleanSupplier cancelRequested) {
        Instant nextHeartbeat = clock.instant();
        while (true) {
            Pod pod = findTaskPod(execution.getRuntimeResourceName());
            if (pod != null && isTerminal(pod)) {
                return readTerminalResult(pod);
            }
            if (cancelRequested.getAsBoolean()) {
                cleanup(execution.getRuntimeResourceName());
                return cancelledResult();
            }
            if (isExpired(execution)) {
                cleanup(execution.getRuntimeResourceName());
                return timedOutResult();
            }
            if (!clock.instant().isBefore(nextHeartbeat)) {
                heartbeat.run();
                nextHeartbeat = clock.instant().plus(heartbeatInterval);
            }
            sleep(properties.getPollInterval());
        }
    }

    /** 恢复任务时优先读取已完成 Pod，避免服务停机时间被误判为脚本超时。 */
    private SandboxRunResult readExistingTerminalResult(SandboxExecution execution) {
        Pod pod = findTaskPod(execution.getRuntimeResourceName());
        return pod != null && isTerminal(pod) ? readTerminalResult(pod) : null;
    }

    private boolean isExpired(SandboxExecution execution) {
        long controlTimeoutSeconds = execution.getTimeoutSeconds()
            + properties.getControlGracePeriod().getSeconds();
        Instant deadline = execution.getStartedAt().plusSeconds(controlTimeoutSeconds);
        return !clock.instant().isBefore(deadline);
    }

    private Pod findTaskPod(String resourceName) {
        List<Pod> pods = client.pods().inNamespace(properties.getNamespace())
            .withLabel("job-name", resourceName).list().getItems();
        return pods.stream().max(Comparator.comparing(
            pod -> pod.getMetadata().getCreationTimestamp(), Comparator.nullsFirst(String::compareTo)))
            .orElse(null);
    }

    private boolean isTerminal(Pod pod) {
        String phase = pod.getStatus() == null ? null : pod.getStatus().getPhase();
        return "Succeeded".equals(phase) || "Failed".equals(phase);
    }

    private SandboxRunResult readTerminalResult(Pod pod) {
        Integer exitCode = exitCode(pod);
        String logs = client.pods().inNamespace(properties.getNamespace())
            .withName(pod.getMetadata().getName()).inContainer(KubernetesTaskResourceFactory.CONTAINER_NAME)
            .getLog();
        return resultParser.parse(logs, exitCode);
    }

    private Integer exitCode(Pod pod) {
        if (pod.getStatus() == null || pod.getStatus().getContainerStatuses() == null) {
            return null;
        }
        return pod.getStatus().getContainerStatuses().stream()
            .filter(status -> KubernetesTaskResourceFactory.CONTAINER_NAME.equals(status.getName()))
            .map(ContainerStatus::getState)
            .filter(Objects::nonNull)
            .map(state -> state.getTerminated())
            .filter(Objects::nonNull)
            .map(ContainerStateTerminated::getExitCode)
            .findFirst().orElse(null);
    }

    private void deleteJob(String resourceName) {
        client.batch().v1().jobs().inNamespace(properties.getNamespace()).withName(resourceName)
            .withPropagationPolicy(DeletionPropagation.FOREGROUND).delete();
    }

    private void waitForJobDeletion(String resourceName) {
        Instant deadline = clock.instant().plus(CLEANUP_WAIT);
        while (client.batch().v1().jobs().inNamespace(properties.getNamespace())
            .withName(resourceName).get() != null) {
            if (!clock.instant().isBefore(deadline)) {
                throw new IllegalStateException("等待 Kubernetes Job 删除超时");
            }
            sleep(Duration.ofMillis(100));
        }
    }

    private SandboxRunResult cancelledResult() {
        return new SandboxRunResult(SandboxExecutionStatus.CANCELLED, null, null, null,
            "脚本执行已取消");
    }

    private SandboxRunResult timedOutResult() {
        return new SandboxRunResult(SandboxExecutionStatus.TIMED_OUT, null, null, null,
            "脚本执行超时");
    }

    private SandboxRunResult unknownResult() {
        return new SandboxRunResult(SandboxExecutionStatus.UNKNOWN, null, null, null,
            "Kubernetes 沙箱执行结果无法确认");
    }

    private void sleep(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Kubernetes 沙箱执行等待被中断", exception);
        }
    }
}
