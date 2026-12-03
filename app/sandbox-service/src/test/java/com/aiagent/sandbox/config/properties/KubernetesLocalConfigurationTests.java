package com.aiagent.sandbox.config.properties;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

/** 验证本地 K8s 配置能够保留节点标签键中的斜杠。 */
class KubernetesLocalConfigurationTests {

    @Test
    void shouldPreserveNodeSelectorLabelKey() throws IOException {
        ClassPathResource resource = new ClassPathResource("application-kubernetes-local.yml");
        PropertySource<?> source = new YamlPropertySourceLoader().load("kubernetes-local", resource).get(0);

        Binder binder = new Binder(ConfigurationPropertySources.from(source));
        AppProperties properties = binder.bind("app", Bindable.of(AppProperties.class)).get();

        assertThat(properties.getKubernetesRuntime().getNodeSelector())
            .containsEntry("aiagent.sandbox/node", "true");
        assertThat(properties.isKubernetesSecurityConfigurationValid()).isTrue();
    }
}
