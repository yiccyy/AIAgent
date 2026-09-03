package com.aiagent.agent.config.model;

import com.aiagent.agent.client.OpenAiToolCallStreamInterceptor;

import lombok.RequiredArgsConstructor;
import org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer;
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

    /**
     * 配置步骤：1. 创建无状态 HTTP 定制器；
     * 2. 为每个模型响应创建独立的工具片段归一化状态。
     */
    @Bean
    public OpenAiHttpClientBuilderCustomizer openAiToolCallStreamCustomizer() {
        return builder -> builder.interceptor(new OpenAiToolCallStreamInterceptor(objectMapper));
    }
}
