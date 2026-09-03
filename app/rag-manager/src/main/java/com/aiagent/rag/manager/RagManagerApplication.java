package com.aiagent.rag.manager;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * RAG 管理服务启动入口。
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class RagManagerApplication {

    public static void main(String[] args) {
        SpringApplication.run(RagManagerApplication.class, args);
    }
}
