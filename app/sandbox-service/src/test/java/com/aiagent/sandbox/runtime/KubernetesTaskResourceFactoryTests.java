package com.aiagent.sandbox.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.aiagent.sandbox.config.properties.AppProperties.ExecutionLimitProperties;
import com.aiagent.sandbox.config.properties.AppProperties.KubernetesRuntimeProperties;
import com.aiagent.sandbox.domain.SandboxExecution;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.batch.v1.Job;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 验证 Job 模板的确定命名、资源上限和关键安全边界。 */
class KubernetesTaskResourceFactoryTests {

    private KubernetesRuntimeProperties properties;
    private KubernetesTaskResourceFactory factory;

    @BeforeEach
    void setUp() {
        properties = new KubernetesRuntimeProperties();
        properties.setRuntimeClassName("gvisor");
        properties.setNodeSelector(Map.of("aiagent.sandbox/node", "true"));
        factory = new KubernetesTaskResourceFactory(properties, new ExecutionLimitProperties());
    }

    @Test
    void shouldBuildImmutableSourceSecret() {
        Secret secret = factory.createSourceSecret(execution());

        assertThat(secret.getMetadata().getName()).isEqualTo("aiagent-sandbox-execution1-source");
        assertThat(secret.getImmutable()).isTrue();
        assertThat(secret.getStringData()).containsEntry("sandbox.py", "print('ok')");
        assertThat(secret.getMetadata().getLabels())
            .containsEntry(KubernetesTaskResourceFactory.EXECUTION_LABEL, "execution-1");
    }

    @Test
    void shouldBuildRestrictedOneShotJob() {
        Job job = factory.createJob(execution());
        Container container = job.getSpec().getTemplate().getSpec().getContainers().get(0);

        assertThat(job.getMetadata().getName()).isEqualTo("aiagent-sandbox-execution1");
        assertThat(job.getSpec().getBackoffLimit()).isZero();
        assertThat(job.getSpec().getActiveDeadlineSeconds()).isEqualTo(25L);
        assertThat(job.getSpec().getTemplate().getSpec().getRestartPolicy()).isEqualTo("Never");
        assertThat(job.getSpec().getTemplate().getSpec().getAutomountServiceAccountToken()).isFalse();
        assertThat(job.getSpec().getTemplate().getSpec().getEnableServiceLinks()).isFalse();
        assertThat(job.getSpec().getTemplate().getSpec().getRuntimeClassName()).isEqualTo("gvisor");
        assertThat(job.getSpec().getTemplate().getSpec().getNodeSelector())
            .containsEntry("aiagent.sandbox/node", "true");
        assertThat(container.getSecurityContext().getReadOnlyRootFilesystem()).isTrue();
        assertThat(container.getSecurityContext().getAllowPrivilegeEscalation()).isFalse();
        assertThat(container.getSecurityContext().getCapabilities().getDrop()).containsExactly("ALL");
        assertThat(container.getResources().getLimits()).containsKeys("cpu", "memory", "ephemeral-storage");
    }

    private SandboxExecution execution() {
        SandboxExecution execution = new SandboxExecution();
        execution.setExecutionId("execution-1");
        execution.setRuntimeResourceName("aiagent-sandbox-execution1");
        execution.setSourceCode("print('ok')");
        execution.setTimeoutSeconds(10);
        return execution;
    }
}
