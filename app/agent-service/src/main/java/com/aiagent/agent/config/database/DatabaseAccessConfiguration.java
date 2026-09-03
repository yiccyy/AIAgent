package com.aiagent.agent.config.database;

import com.aiagent.agent.config.properties.AppProperties.DatabaseOperationProperties;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 数据库阻塞调用线程池配置。
 */
@Configuration
public class DatabaseAccessConfiguration {

    /** 创建 MyBatis 阻塞操作的独立执行资源，避免数据库访问阻塞 WebFlux 事件线程。
     *
     * 创建步骤：1、读取重启生效的数据库线程池配置；
     * 2、创建独立、有界且可观测的执行器。
     */
    @Bean(destroyMethod = "close")
    public DatabaseOperationScheduler databaseOperationScheduler(DatabaseOperationProperties properties,
        MeterRegistry meterRegistry) {
        return new DatabaseOperationScheduler(properties, meterRegistry);
    }
}
