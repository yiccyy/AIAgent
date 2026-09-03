package com.aiagent.agent;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Agent 核心服务启动入口。
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class AgentServiceApplication {

    /** 启动 Agent 服务，为任务执行链装配模型、工具、事件和持久化基础设施。 */
    public static void main(String[] args) {
        SpringApplication.run(AgentServiceApplication.class, args);
    }
}
