package com.aiagent.sandbox.runtime;

import com.aiagent.sandbox.config.properties.AppProperties.ExecutionLimitProperties;
import com.aiagent.sandbox.config.properties.AppProperties.KubernetesRuntimeProperties;
import com.aiagent.sandbox.domain.SandboxExecution;
import io.fabric8.kubernetes.api.model.EnvVar;
import io.fabric8.kubernetes.api.model.EnvVarBuilder;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.ContainerBuilder;
import io.fabric8.kubernetes.api.model.PodTemplateSpec;
import io.fabric8.kubernetes.api.model.PodTemplateSpecBuilder;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.api.model.Volume;
import io.fabric8.kubernetes.api.model.VolumeBuilder;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.api.model.batch.v1.Job;
import io.fabric8.kubernetes.api.model.batch.v1.JobBuilder;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 根据持久化任务构造确定名称的 Secret 和 Job，支持服务重启后接管原资源。 */
@Component
public class KubernetesTaskResourceFactory {

    static final String EXECUTION_LABEL = "aiagent.sandbox/execution-id";
    static final String TASK_LABEL = "aiagent.sandbox/task";
    static final String CONTAINER_NAME = "python-runner";

    private final KubernetesRuntimeProperties properties;
    private final ExecutionLimitProperties limits;

    public KubernetesTaskResourceFactory(KubernetesRuntimeProperties properties,
        ExecutionLimitProperties limits) {
        this.properties = properties;
        this.limits = limits;
    }

    public Secret createSourceSecret(SandboxExecution execution) {
        return new SecretBuilder()
            .withNewMetadata()
                .withName(sourceSecretName(execution.getRuntimeResourceName()))
                .withNamespace(properties.getNamespace())
                .withLabels(labels(execution))
            .endMetadata()
            .withType("Opaque")
            .withImmutable(true)
            .addToStringData("sandbox.py", execution.getSourceCode())
            .build();
    }

    /**
     * 安全边界：1、非特权只读容器；2、资源上限和内存临时盘；
     * 3、不挂载集群身份；4、节点和 RuntimeClass 由部署配置约束。
     */
    public Job createJob(SandboxExecution execution) {
        Map<String, String> labels = labels(execution);
        return new JobBuilder()
            .withNewMetadata()
                .withName(execution.getRuntimeResourceName())
                .withNamespace(properties.getNamespace())
                .withLabels(labels)
            .endMetadata()
            .withNewSpec()
                .withBackoffLimit(0)
                .withActiveDeadlineSeconds(execution.getTimeoutSeconds()
                    + properties.getControlGracePeriod().getSeconds())
                .withTtlSecondsAfterFinished(properties.getSafetyCleanupSeconds())
                .withTemplate(createPodTemplate(execution, labels))
            .endSpec()
            .build();
    }

    private PodTemplateSpec createPodTemplate(SandboxExecution execution, Map<String, String> labels) {
        return new PodTemplateSpecBuilder()
            .withNewMetadata().withLabels(labels).endMetadata()
            .withNewSpec()
                .withRestartPolicy("Never")
                .withAutomountServiceAccountToken(false)
                .withEnableServiceLinks(false)
                .withHostNetwork(false)
                .withHostPID(false)
                .withHostIPC(false)
                .withTerminationGracePeriodSeconds(1L)
                .withRuntimeClassName(optional(properties.getRuntimeClassName()))
                .withNodeSelector(properties.getNodeSelector())
                .withContainers(createContainer(execution))
                .withVolumes(createVolumes(execution))
            .endSpec()
            .build();
    }

    private Container createContainer(SandboxExecution execution) {
        return new ContainerBuilder()
            .withName(CONTAINER_NAME)
            .withImage(properties.getRunnerImage())
            .withImagePullPolicy(properties.getImagePullPolicy())
            .withEnv(environment(execution))
            .withNewSecurityContext()
                .withAllowPrivilegeEscalation(false)
                .withReadOnlyRootFilesystem(true)
                .withRunAsNonRoot(true)
                .withRunAsUser(65534L)
                .withRunAsGroup(65534L)
                .withNewCapabilities().withDrop("ALL").endCapabilities()
                .withNewSeccompProfile().withType("RuntimeDefault").endSeccompProfile()
            .endSecurityContext()
            .withNewResources()
                .addToRequests("cpu", cpuQuantity())
                .addToLimits("cpu", cpuQuantity())
                .addToRequests("memory", byteQuantity(limits.getMemoryLimitBytes()))
                .addToLimits("memory", byteQuantity(limits.getMemoryLimitBytes()))
                .addToRequests("ephemeral-storage", byteQuantity(limits.getTemporaryDirectoryBytes()))
                .addToLimits("ephemeral-storage", byteQuantity(limits.getTemporaryDirectoryBytes()))
            .endResources()
            .addNewVolumeMount().withName("source").withMountPath("/sandbox/source")
                .withReadOnly(true).endVolumeMount()
            .addNewVolumeMount().withName("temporary").withMountPath("/tmp").endVolumeMount()
            .build();
    }

    private List<Volume> createVolumes(SandboxExecution execution) {
        Volume source = new VolumeBuilder().withName("source").withNewSecret()
            .withSecretName(sourceSecretName(execution.getRuntimeResourceName()))
            .withDefaultMode(292).endSecret().build();
        Volume temporary = new VolumeBuilder().withName("temporary").withNewEmptyDir()
            .withMedium("Memory").withSizeLimit(byteQuantity(limits.getTemporaryDirectoryBytes()))
            .endEmptyDir().build();
        return List.of(source, temporary);
    }

    public String sourceSecretName(String resourceName) {
        return resourceName + "-source";
    }

    private List<EnvVar> environment(SandboxExecution execution) {
        return List.of(
            env("SANDBOX_TIMEOUT_SECONDS", String.valueOf(execution.getTimeoutSeconds())),
            env("SANDBOX_MAXIMUM_OUTPUT_BYTES", String.valueOf(limits.getMaximumOutputBytes()))
        );
    }

    private EnvVar env(String name, String value) {
        return new EnvVarBuilder().withName(name).withValue(value).build();
    }

    private Map<String, String> labels(SandboxExecution execution) {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put(TASK_LABEL, "true");
        labels.put(EXECUTION_LABEL, execution.getExecutionId());
        return labels;
    }

    private Quantity cpuQuantity() {
        long milliCpu = Math.round(limits.getCpuLimit() * 1000D);
        return new Quantity(milliCpu + "m");
    }

    private Quantity byteQuantity(long bytes) {
        return new Quantity(String.valueOf(bytes));
    }

    private String optional(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
