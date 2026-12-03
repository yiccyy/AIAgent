package com.aiagent.agent.observability.management;

import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

/** 管理 SQL 设置驱动执行超时，线程中断不能代替数据库侧超时。 */
@Configuration
@ConditionalOnProperty(name = "app.observability.enabled", havingValue = "true")
public class ObservationJdbcConfiguration {
    /** 为观测SQL设置独立执行超时，不改变MyBatis业务流程。 */
    @Bean
    @Primary
    public JdbcTemplate observationJdbcTemplate(DataSource source, ObservationProperties properties) {
        JdbcTemplate template = new JdbcTemplate(source);
        template.setQueryTimeout(properties.getSqlTimeoutSeconds());
        return template;
    }
}
