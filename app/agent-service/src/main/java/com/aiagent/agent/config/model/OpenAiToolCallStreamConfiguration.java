package com.aiagent.agent.config.model;

import com.aiagent.agent.client.OpenAiToolCallStreamInterceptor;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

/**
 * OpenAI 兼容模型的流式工具调用配置。
 */
@Configuration(proxyBeanMethods = false)
@RequiredArgsConstructor
public class OpenAiToolCallStreamConfiguration {

    private final ObjectMapper objectMapper;

    /** 创建模型流拦截器，确保手工创建的 OpenAI 客户端也经过协议归一化。 */
    @Bean
    public OpenAiToolCallStreamInterceptor openAiToolCallStreamInterceptor() {
        return new OpenAiToolCallStreamInterceptor(objectMapper);
    }
}
