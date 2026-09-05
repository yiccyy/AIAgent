package com.aiagent.agent.llm.adapter;

import com.aiagent.agent.config.model.ModelExecutionScheduler;
import com.aiagent.agent.config.properties.AppProperties.LlmProperties;
import com.aiagent.agent.config.properties.AppProperties.ModelExecutionProperties;
import com.aiagent.agent.common.exception.AgentException;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.mock;

/** 验证 DeepSeek 提供方能够创建统一 Llm 网关，并在密钥缺失时快速失败。 */
class DeepSeekLlmGatewayTests {

    @Test
    void shouldCreateGatewayWithOpenAiCompatibleConfiguration() {
        // 1、准备连接配置；2、创建网关；3、验证检查过程不触发真实网络请求。
        DeepSeekLlmGateway gateway = createGateway("test-key");

        assertThatCode(gateway::checkConfigured).doesNotThrowAnyException();
        gateway.close();
    }

    @Test
    void shouldRejectMissingApiKey() {
        // 1、准备缺少 API Key 的配置；2、创建网关；3、验证启动阶段直接报告配置错误。
        assertThatThrownBy(() -> createGateway(""))
            .isInstanceOf(AgentException.class)
            .hasMessage("模型 API Key 未配置，请检查配置中心或环境变量");
    }

    /** 创建不连接网络的 DeepSeek 网关，客户端只在后续 stream 或 summary 调用时访问服务。 */
    private DeepSeekLlmGateway createGateway(String apiKey) {
        LlmProperties properties = new LlmProperties();
        properties.setProvider("deepseek");
        properties.setApiKey(apiKey);
        return new DeepSeekLlmGateway(properties, mock(ModelExecutionScheduler.class),
            new ModelExecutionProperties());
    }
}
