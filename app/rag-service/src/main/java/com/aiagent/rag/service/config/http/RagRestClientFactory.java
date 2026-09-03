package com.aiagent.rag.service.config.http;

import java.time.Duration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** 创建 RAG 服务使用的同步 HTTP 客户端，并统一设置连接和读取超时。 */
public final class RagRestClientFactory {

    private RagRestClientFactory() {
    }

    /**
     * 创建步骤：1、设置连接超时；2、设置读取超时；3、创建带基础地址的 RestClient。
     *
     * @param baseUrl 下游服务基础地址
     * @param timeout 单次请求的连接和读取超时时间
     * @return 已设置超时的同步 HTTP 客户端
     */
    public static RestClient create(String baseUrl, Duration timeout) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(timeout);
        requestFactory.setReadTimeout(timeout);
        return RestClient.builder().baseUrl(baseUrl).requestFactory(requestFactory).build();
    }
}
