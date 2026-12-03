package com.aiagent.agent.config.properties;

import com.aiagent.agent.config.properties.AppProperties.DatabaseOperationProperties;
import com.aiagent.agent.config.properties.AppProperties.ConversationProperties;
import com.aiagent.agent.config.properties.AppProperties.AgentTaskProperties;
import com.aiagent.agent.config.properties.AppProperties.AgentLoopProperties;
import com.aiagent.agent.config.properties.AppProperties.ToolExecutionProperties;
import com.aiagent.agent.config.properties.AppProperties.ModelExecutionProperties;
import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.config.properties.AppProperties.McpToolRegistryProperties;
import com.aiagent.agent.config.properties.AppProperties.UserContextProperties;
import com.aiagent.agent.config.properties.AppProperties.AgentPromptProperties;
import com.aiagent.agent.config.properties.AppProperties.LlmProperties;
import com.aiagent.agent.config.properties.AppProperties.TitleModelProperties;
import com.aiagent.agent.config.model.ModelExecutionScheduler;
import com.aiagent.agent.config.task.TaskHeartbeatScheduler;
import com.aiagent.agent.config.tool.McpToolDiscoveryScheduler;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 暴露 AppProperties 的配置域视图。
 *
 * <p>执行步骤：1、只绑定一个 app 根配置；</p>
 * <p>2、将内部配置对象以只读引用形式暴露给现有组件；</p>
 * <p>3、确保组件无需重复声明配置前缀，且所有配置仍由根对象统一校验。</p>
 */
@Configuration(proxyBeanMethods = false)
public class AppPropertiesBeansConfiguration {

    /** 固定使用 UTC 的应用时钟，核心流程通过依赖注入获得可替换的时间来源。 */
    @Bean
    public Clock utcClock() {
        return Clock.systemUTC();
    }

    @Bean
    public AppProperties.DatabaseOperationProperties databaseOperationProperties(AppProperties properties) {
        return properties.getDatabaseOperation();
    }

    @Bean
    public AppProperties.ConversationProperties conversationProperties(AppProperties properties) {
        return properties.getConversation();
    }

    @Bean
    public AppProperties.AgentTaskProperties agentTaskProperties(AppProperties properties) {
        return properties.getTask();
    }

    /** 1、读取根配置；2、暴露 Agent 主循环业务预算。 */
    @Bean
    public AgentLoopProperties agentLoopProperties(AppProperties properties) {
        return properties.getAgentLoop();
    }

    @Bean
    public AppProperties.ToolExecutionProperties toolExecutionProperties(AppProperties properties) {
        return properties.getToolExecution();
    }

    /** 1、读取根配置；2、暴露模型调用线程池配置引用。 */
    @Bean
    public AppProperties.ModelExecutionProperties modelExecutionProperties(AppProperties properties) {
        return properties.getModelExecution();
    }

    /** 1、读取根配置；2、暴露模型提供方配置；3、供具体模型网关按启动配置装配。 */
    @Bean
    public LlmProperties llmProperties(AppProperties properties) {
        return properties.getLlm();
    }

    /** 1、读取标题模型配置；2、只向标题适配器暴露小模型选择。 */
    @Bean
    public TitleModelProperties titleModelProperties(AppProperties properties) {
        return properties.getTitleModel();
    }

    /** 1、读取模型线程池配置；2、注册独立调度器；3、由 Spring 负责生命周期关闭。 */
    @Bean
    public ModelExecutionScheduler modelExecutionScheduler(
        AppProperties.ModelExecutionProperties properties, MeterRegistry meterRegistry) {
        return new ModelExecutionScheduler(properties, meterRegistry);
    }

    /** 1、读取任务线程池容量；2、创建独立心跳调度器；3、由 Spring 负责释放资源。 */
    @Bean(destroyMethod = "close")
    public TaskHeartbeatScheduler taskHeartbeatScheduler(
        AppProperties.AgentTaskProperties properties, MeterRegistry meterRegistry) {
        return new TaskHeartbeatScheduler(properties, meterRegistry);
    }

    @Bean
    public AppProperties.ToolCallProperties toolCallProperties(AppProperties properties) {
        return properties.getToolCall();
    }

    /** 1、读取根配置；2、暴露 MCP 工具注册表配置；3、供缓存和发现线程池共享同一份校验结果。 */
    @Bean
    public AppProperties.McpToolRegistryProperties mcpToolRegistryProperties(AppProperties properties) {
        return properties.getMcpToolRegistry();
    }

    /** 1、读取工具列表发现配置；2、创建独立有界调度器；3、由 Spring 负责停机释放资源。 */
    @Bean(destroyMethod = "close")
    public McpToolDiscoveryScheduler mcpToolDiscoveryScheduler(
        AppProperties.McpToolRegistryProperties properties, MeterRegistry meterRegistry) {
        return new McpToolDiscoveryScheduler(properties, meterRegistry);
    }

    @Bean
    public AppProperties.UserContextProperties userContextProperties(AppProperties properties) {
        return properties.getUserContext();
    }

    /** 1、读取评测开关；2、向内部追踪控制器暴露同一份配置引用。 */
    @Bean
    public AppProperties.EvaluationProperties evaluationProperties(AppProperties properties) {
        return properties.getEvaluation();
    }

    @Bean
    public AppProperties.AgentPromptProperties agentPromptProperties(AppProperties properties) {
        return properties.getPrompt();
    }
}
