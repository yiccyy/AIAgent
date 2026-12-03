package com.aiagent.sandbox;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 沙箱服务启动入口，负责持久化任务并调度隔离容器执行。 */
@EnableScheduling
@SpringBootApplication
@ConfigurationPropertiesScan
public class SandboxServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(SandboxServiceApplication.class, args);
    }
}
