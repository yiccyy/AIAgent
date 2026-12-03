package com.aiagent.sandbox.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.aiagent.sandbox.config.properties.AppProperties.ExecutionLimitProperties;
import com.aiagent.sandbox.config.properties.AppProperties.KubernetesRuntimeProperties;
import com.aiagent.sandbox.config.properties.AppProperties.SandboxWorkerProperties;
import com.aiagent.sandbox.domain.SandboxExecution;
import com.aiagent.sandbox.domain.SandboxExecutionStatus;
import com.aiagent.sandbox.domain.SandboxRunResult;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import java.time.Clock;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** 验证 K8s 资源创建和取消清理通过真实客户端协议完成。 */
@EnableKubernetesMockClient(crud = true)
class KubernetesSandboxRuntimeTests {

    KubernetesClient client;

    @Test
    void shouldCreateAndCleanupResourcesWhenCancelled() {
        KubernetesRuntimeProperties properties = new KubernetesRuntimeProperties();
        KubernetesTaskResourceFactory factory = new KubernetesTaskResourceFactory(
            properties, new ExecutionLimitProperties());
        KubernetesSandboxRuntime runtime = new KubernetesSandboxRuntime(client, properties, factory,
            new KubernetesResultParser(), new SandboxWorkerProperties(), Clock.systemUTC());

        SandboxRunResult result = runtime.execute(execution(), () -> { }, () ->
            client.batch().v1().jobs().inNamespace(properties.getNamespace())
                .withName("aiagent-sandbox-execution1").get() != null);

        assertThat(result.getStatus()).isEqualTo(SandboxExecutionStatus.CANCELLED);
        assertThat(client.batch().v1().jobs().inNamespace(properties.getNamespace()).list().getItems())
            .isEmpty();
        assertThat(client.secrets().inNamespace(properties.getNamespace()).list().getItems()).isEmpty();
    }

    @Test
    void shouldReportApiAvailability() {
        KubernetesRuntimeProperties properties = new KubernetesRuntimeProperties();
        KubernetesSandboxRuntime runtime = new KubernetesSandboxRuntime(client, properties,
            new KubernetesTaskResourceFactory(properties, new ExecutionLimitProperties()),
            new KubernetesResultParser(), new SandboxWorkerProperties(), Clock.systemUTC());

        assertThat(runtime.isAvailable()).isTrue();
    }

    private SandboxExecution execution() {
        SandboxExecution execution = new SandboxExecution();
        execution.setExecutionId("execution-1");
        execution.setRuntimeResourceName("aiagent-sandbox-execution1");
        execution.setSourceCode("print('ok')");
        execution.setTimeoutSeconds(10);
        execution.setStartedAt(Instant.now());
        return execution;
    }
}
