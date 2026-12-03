package com.aiagent.sandbox.config.runtime;

import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 仅在选择 Kubernetes 运行时时创建客户端，自动适配本地 kubeconfig 或集群内身份。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "app.sandbox-runtime", name = "type", havingValue = "kubernetes")
public class KubernetesClientConfiguration {

    @Bean(destroyMethod = "close")
    public KubernetesClient kubernetesClient() {
        return new KubernetesClientBuilder().build();
    }
}
