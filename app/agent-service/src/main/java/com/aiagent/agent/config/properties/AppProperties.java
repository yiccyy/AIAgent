package com.aiagent.agent.config.properties;

import com.aiagent.agent.conversation.enums.ConversationMode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * Agent 服务的应用配置根对象。
 *
 * <p>执行步骤：1、由 Spring Boot 统一绑定 app 前缀；2、通过内部配置类隔离不同配置域；
 * 3、在根对象上统一完成嵌套配置校验，避免同一前缀拆成多个配置 Bean。</p>
 */
@Getter
@Setter
@Validated
@ConfigurationProperties(prefix = "app")
public class AppProperties {

    /** 数据库阻塞操作线程池配置。 */
    @Valid
    private DatabaseOperationProperties databaseOperation = new DatabaseOperationProperties();

    /** 会话缓存、清理任务和上下文构建配置。 */
    @Valid
    private ConversationProperties conversation = new ConversationProperties();

    /** 后台排障任务生命周期配置。 */
    @Valid
    private AgentTaskProperties task = new AgentTaskProperties();

    /** Agent 主循环的模型轮次、累计耗时和协议纠错预算。 */
    @Valid
    private AgentLoopProperties agentLoop = new AgentLoopProperties();

    /** 工具执行线程池配置。 */
    @Valid
    private ToolExecutionProperties toolExecution = new ToolExecutionProperties();

    /** 摘要模型调用线程池配置。 */
    @Valid
    private ModelExecutionProperties modelExecution = new ModelExecutionProperties();

    /** 模型提供方和供应商连接配置。 */
    @Valid
    private LlmProperties llm = new LlmProperties();

    /** 会话标题小模型配置，只负责选择模型，不进入 Agent 主循环。 */
    @Valid
    private TitleModelProperties titleModel = new TitleModelProperties();

    /** 工具调用次数、重试和结果长度配置。 */
    @Valid
    private ToolCallProperties toolCall = new ToolCallProperties();

    /** MCP 工具注册表缓存、刷新和发现线程池配置。 */
    @Valid
    private McpToolRegistryProperties mcpToolRegistry = new McpToolRegistryProperties();

    /** 网关用户身份和本地开发身份配置。 */
    @Valid
    private UserContextProperties userContext = new UserContextProperties();

    /** Agent 按知识答疑和问题排查模式拆分的提示词配置。 */
    @Valid
    private AgentPromptProperties prompt = new AgentPromptProperties();

    /** 本地端到端评测追踪配置，默认关闭以避免暴露原始工具结果。 */
    @Valid
    private EvaluationProperties evaluation = new EvaluationProperties();

    /** MyBatis 数据库操作线程池的基础设施配置，修改后需要重启服务生效。 */
    @Getter
    @Setter
    public static class DatabaseOperationProperties {

        @Min(1)
        @Max(256)
        /** 数据库专用线程池的固定工作线程数。 */
        private int workerCount = 8;

        @Min(0)
        @Max(10000)
        /** 数据库任务有界等待队列容量。 */
        private int queueCapacity = 16;

        @NotNull
        /** 数据库任务允许在本地队列等待的最长时间。 */
        private Duration maxQueueWait = Duration.ofMillis(200);

        @NotNull
        /** 服务停止时等待数据库任务完成的最长时间。 */
        private Duration shutdownTimeout = Duration.ofSeconds(30);

        /** 1、检查最大排队时间；2、限制交互请求在本地队列中的滞留时长。 */
        @AssertTrue(message = "数据库操作最大排队时间必须在一毫秒到三十秒之间")
        public boolean isMaxQueueWaitValid() {
            return isDurationWithin(maxQueueWait, Duration.ofMillis(1), Duration.ofSeconds(30));
        }

        /** 1、检查停机等待时间；2、限制为合理范围，避免进程停止无限等待。 */
        @AssertTrue(message = "数据库操作线程池停机等待时间必须在一秒到两分钟之间")
        public boolean isShutdownTimeoutValid() {
            return isDurationWithin(shutdownTimeout, Duration.ofSeconds(1), Duration.ofMinutes(2));
        }

        /** 1、拒绝空时长；2、按闭区间校验基础设施配置。 */
        private boolean isDurationWithin(Duration value, Duration minimum, Duration maximum) {
            return value != null && value.compareTo(minimum) >= 0 && value.compareTo(maximum) <= 0;
        }
    }

    /** 会话缓存、数据保留、清理任务和上下文构建策略配置。 */
    @Getter
    @Setter
    public static class ConversationProperties {

        @NotNull
        /** Redis 会话缓存的保留时间。 */
        private Duration cacheRetention = Duration.ofDays(7);

        @NotNull
        /** 单次会话缓存原子重建允许占用的最长时间。 */
        private Duration cacheRebuildTimeout = Duration.ofSeconds(2);

        @NotNull
        /** 已删除会话及其数据的保留时间。 */
        private Duration deletedConversationRetention = Duration.ofDays(30);

        @Min(20)
        @Max(5000)
        /** 每组会话或问题缓存最多保留的消息、事件数量，超限回源而不裁剪未覆盖历史。 */
        private int maxCachedMessages = 500;

        @NotNull
        /** 清理任务首次运行前的延迟。 */
        private Duration cleanupInitialDelay = Duration.ofSeconds(30);

        @NotNull
        /** 清理任务的执行周期。 */
        private Duration cleanupInterval = Duration.ofDays(1);

        @Min(1)
        @Max(100)
        /** 构建模型上下文时保留的最近会话轮数。 */
        private int recentMessageRounds = 12;

        @Min(1024)
        @Max(1000000)
        /** 单次模型请求允许使用的最大上下文 Token 数，超过 64k 后启动分阶段上下文压缩。 */
        private int maxContextTokens = 64000;
    }

    /** 后台排障任务的事件保留、心跳检测和失联检查配置。 */
    @Getter
    @Setter
    public static class AgentTaskProperties {

        @Min(1)
        @Max(256)
        /** Agent 主循环专用线程池的固定工作线程数。 */
        private int workerCount = 4;

        @Min(0)
        @Max(10000)
        /** Agent 主循环的有界等待队列容量。 */
        private int queueCapacity = 8;

        @NotNull
        /** Agent 主循环任务允许在本地队列等待的最长时间。 */
        private Duration maxQueueWait = Duration.ofMillis(200);

        @NotNull
        /** 服务停止时等待 Agent 主循环结束的最长时间。 */
        private Duration shutdownTimeout = Duration.ofSeconds(30);

        @NotNull
        /** 任务事件在 Redis Stream 中保留的时间。 */
        private Duration eventRetention = Duration.ofHours(24);

        /** 与事件保留窗口配合限制首段测量内存，默认一万条元数据约数MiB，重启后生效。 */
        @Min(1)
        @Max(100000)
        private int firstAnswerPendingLimit = 10000;


        @NotNull
        /** 任务被判定为失联前允许没有心跳的时间。 */
        private Duration heartbeatTimeout = Duration.ofSeconds(60);

        @NotNull
        /** 后台任务刷新数据库执行租约的间隔。 */
        private Duration heartbeatInterval = Duration.ofSeconds(20);

        @NotNull
        /** 失联扫描器首次运行前的延迟。 */
        private Duration unresponsiveCheckInitialDelay = Duration.ofSeconds(30);

        @NotNull
        /** 失联扫描器两次检查之间的间隔。 */
        private Duration unresponsiveCheckInterval = Duration.ofSeconds(30);

        /**
         * 校验心跳配置，避免正常任务因心跳间隔不合理而被误判为失联。
         *
         * 校验步骤：1、检查心跳间隔是否为非负数；2、确保心跳间隔小于失联判定时间。
         * 这样可以避免正常执行中的任务被错误标记为失联。
         */
        @AssertTrue(message = "任务心跳间隔必须小于失联判定时间")
        public boolean isHeartbeatConfigurationValid() {
            return heartbeatInterval != null && heartbeatTimeout != null
                && !heartbeatInterval.isNegative()
                && heartbeatInterval.compareTo(heartbeatTimeout) < 0;
        }
    }

    /** Agent 主循环业务预算，限制模型决策链而不是底层线程池。 */
    @Getter
    @Setter
    public static class AgentLoopProperties {

        @Min(2)
        @Max(20)
        /** 知识答疑允许使用的最大模型轮次，包含最终回答。 */
        private int knowledgeMaxModelRounds = 4;

        @Min(2)
        @Max(30)
        /** 问题排查允许使用的最大模型轮次，包含最终回答。 */
        private int problemMaxModelRounds = 10;

        @NotNull
        /** 知识答疑等待模型响应的累计硬上限。 */
        private Duration knowledgeMaxModelDuration = Duration.ofSeconds(60);

        @NotNull
        /** 问题排查等待模型响应的累计硬上限。 */
        private Duration problemMaxModelDuration = Duration.ofSeconds(180);

        @NotNull
        /** 知识答疑为最后回答预留的模型耗时。 */
        private Duration knowledgeFinalAnswerReserve = Duration.ofSeconds(10);

        @NotNull
        /** 问题排查为最后回答预留的模型耗时。 */
        private Duration problemFinalAnswerReserve = Duration.ofSeconds(20);

        @Min(0)
        @Max(5)
        /** 模型未正确提交任务结果后允许的纠错次数。 */
        private int maxTaskOutcomeRetries = 2;

        /** 按对话模式返回模型轮次硬上限。 */
        public int getMaxModelRounds(ConversationMode mode) {
            return mode == ConversationMode.KNOWLEDGE ? knowledgeMaxModelRounds : problemMaxModelRounds;
        }

        /** 按对话模式返回模型累计耗时硬上限。 */
        public Duration getMaxModelDuration(ConversationMode mode) {
            return mode == ConversationMode.KNOWLEDGE
                ? knowledgeMaxModelDuration : problemMaxModelDuration;
        }

        /** 按对话模式返回最后回答的耗时预留。 */
        public Duration getFinalAnswerReserve(ConversationMode mode) {
            return mode == ConversationMode.KNOWLEDGE
                ? knowledgeFinalAnswerReserve : problemFinalAnswerReserve;
        }

        /**
         * 校验步骤：1、检查时长为正且不超过一小时；2、确保最终回答预留小于累计硬上限。
         * 这样既避免时间纳秒转换溢出，也确保最终回答不会被前序轮次完全挤占。
         */
        @AssertTrue(message = "Agent 模型耗时上限必须为正数，"
            + "且最终回答预留必须小于累计耗时上限")
        public boolean isModelDurationBudgetValid() {
            return isValidDurationPair(knowledgeMaxModelDuration, knowledgeFinalAnswerReserve)
                && isValidDurationPair(problemMaxModelDuration, problemFinalAnswerReserve);
        }

        /** 1、拒绝空值和非正数；2、确保预留严格小于总预算。 */
        private boolean isValidDurationPair(Duration maximum, Duration reserve) {
            return maximum != null && reserve != null && !maximum.isZero() && !maximum.isNegative()
                && maximum.compareTo(Duration.ofHours(1)) <= 0
                && !reserve.isZero() && !reserve.isNegative() && reserve.compareTo(maximum) < 0;
        }
    }

    /** 工具调用的线程隔离、单任务并发和排队保护配置。 */
    @Getter
    @Setter
    public static class ToolExecutionProperties {

        @Min(1)
        @Max(256)
        /** 工具专用线程池的核心和最大线程数，固定线程池避免动态扩容抖动。 */
        private int workerCount = 8;

        @Min(0)
        @Max(10000)
        /** 工具任务有界等待队列容量，超过后触发可感知拒绝。 */
        private int queueCapacity = 8;

        @Min(1)
        @Max(20)
        /** 单个 Agent 任务最多同时占用的工具执行槽位。 */
        private int maxConcurrencyPerTask = 4;

        @NotNull
        /** 工具任务在本地队列允许等待的最长时间。 */
        private Duration maxQueueWait = Duration.ofMillis(200);

        @NotNull
        /** 服务停止时等待工具线程池完成在途任务的最长时间。 */
        private Duration shutdownTimeout = Duration.ofSeconds(30);

        /**
         * 校验工具并发配置，避免单个任务申请超过线程池实际可提供的执行槽位。
         *
         * 校验步骤：1、限制单任务并发不能超过工作线程数；
         * 2、避免一个任务提交无效的过量并发。
         */
        @AssertTrue(message = "单任务工具并发数不能超过工具工作线程数")
        public boolean isTaskConcurrencyValid() {
            return maxConcurrencyPerTask <= workerCount;
        }

        /** 1、检查最大排队时间；2、限制为一毫秒到三十秒，避免请求长期滞留。 */
        @AssertTrue(message = "工具最大排队时间必须在一毫秒到三十秒之间")
        public boolean isMaxQueueWaitValid() {
            return isDurationWithin(maxQueueWait, Duration.ofMillis(1), Duration.ofSeconds(30));
        }

        /** 1、检查停机等待时间；2、限制为一秒到两分钟，避免停机无限等待。 */
        @AssertTrue(message = "工具线程池停机等待时间必须在一秒到两分钟之间")
        public boolean isShutdownTimeoutValid() {
            return isDurationWithin(shutdownTimeout, Duration.ofSeconds(1), Duration.ofMinutes(2));
        }

        /** 1、拒绝空时长；2、按闭区间校验配置。 */
        private boolean isDurationWithin(Duration value, Duration minimum, Duration maximum) {
            return value != null && value.compareTo(minimum) >= 0 && value.compareTo(maximum) <= 0;
        }
    }

    /** 摘要模型调用的线程隔离、排队和超时配置。 */
    @Getter
    @Setter
    public static class ModelExecutionProperties {

        @Min(1)
        @Max(256)
        /** 模型调用的固定工作线程数，需按下游并发配额调整。 */
        private int workerCount = 4;

        @Min(0)
        @Max(10000)
        /** 模型任务有界等待队列容量，避免请求无限堆积。 */
        private int queueCapacity = 8;

        @NotNull
        /** 模型任务允许在本地队列等待的最长时间。 */
        private Duration maxQueueWait = Duration.ofMillis(200);

        @NotNull
        /** 单次摘要模型调用最长耗时。 */
        private Duration requestTimeout = Duration.ofSeconds(30);

        @NotNull
        /** 单次 Agent 流式模型调用最长耗时，覆盖模型长时间不再返回数据的场景。 */
        private Duration streamTimeout = Duration.ofSeconds(90);

        @NotNull
        /** 服务停止时等待模型线程池完成在途任务的最长时间。 */
        private Duration shutdownTimeout = Duration.ofSeconds(30);

        /** 1、检查排队时间；2、避免摘要任务长期占用线程池队列。 */
        @AssertTrue(message = "模型任务最大排队时间必须在一毫秒到三十秒之间")
        public boolean isMaxQueueWaitValid() {
            return isDurationWithin(maxQueueWait, Duration.ofMillis(1), Duration.ofSeconds(30));
        }

        /** 1、检查模型调用超时；2、避免模型调用无限占用工作线程。 */
        @AssertTrue(message = "模型请求超时时间必须在一秒到五分钟之间")
        public boolean isRequestTimeoutValid() {
            return isDurationWithin(requestTimeout, Duration.ofSeconds(1), Duration.ofMinutes(5));
        }

        /** 1、检查流式调用超时；2、避免模型流永久占用 Agent 执行线程。 */
        @AssertTrue(message = "模型流式调用超时时间必须在一秒到十五分钟之间")
        public boolean isStreamTimeoutValid() {
            return isDurationWithin(streamTimeout, Duration.ofSeconds(1), Duration.ofMinutes(15));
        }

        /** 1、检查停机等待时间；2、限制为一秒到两分钟。 */
        @AssertTrue(message = "模型线程池停机等待时间必须在一秒到两分钟之间")
        public boolean isShutdownTimeoutValid() {
            return isDurationWithin(shutdownTimeout, Duration.ofSeconds(1), Duration.ofMinutes(2));
        }

        /** 1、拒绝空时长；2、按闭区间校验基础设施配置。 */
        private boolean isDurationWithin(Duration value, Duration minimum, Duration maximum) {
            return value != null && value.compareTo(minimum) >= 0 && value.compareTo(maximum) <= 0;
        }
    }

    /** 模型提供方配置，服务启动时确定一次，不支持运行时切换。 */
    @Getter
    @Setter
    public static class LlmProperties {

        @NotBlank
        /** 当前应用使用的模型提供方，支持 qwen 和 deepseek。 */
        private String provider = "deepseek";

        @NotBlank
        /** 当前提供方的 API Key，只允许从环境变量或配置中心注入。 */
        private String apiKey = "";

        @NotBlank
        /** 当前提供方的 OpenAI 兼容接口地址。 */
        private String baseUrl = "https://api.deepseek.com";

        @NotBlank
        /** 当前提供方使用的模型名称。 */
        private String model = "deepseek-flash";

        /** 是否启用模型思考模式；默认关闭以优先保证排障交互响应速度。 */
        private boolean thinkingEnabled;

        @Min(256)
        @Max(32768)
        /** 动态切换到深度思考时允许使用的最大思考 Token 数。 */
        private int deepThinkingBudget = 4096;

        /** 1、限制提供方取值；2、避免没有任何条件 Bean 能够装配。 */
        @AssertTrue(message = "模型提供方只能配置为 qwen 或 deepseek")
        public boolean isProviderValid() {
            return "qwen".equals(provider) || "deepseek".equals(provider);
        }
    }

    /**
     * 会话标题小模型配置。
     *
     * <p>标题模型复用 app.llm 的供应商连接和并发预算，
     * 仅独立选择模型，避免重复维护密钥和连接容量。</p>
     */
    @Getter
    @Setter
    public static class TitleModelProperties {

        @NotBlank
        /** 标题生成使用的小模型名称，服务启动后不支持运行时切换。 */
        private String model = "deepseek-flash";
    }

    /** 查询型工具的调用次数、重试次数和结果长度配置。 */
    @Getter
    @Setter
    public static class ToolCallProperties {

        @Min(1)
        @Max(100)
        /** 单个任务生命周期内允许的工具调用总数。 */
        private int maxCallsPerTask = 12;

        @Min(1)
        @Max(20)
        /** 单次模型响应最多允许携带的工具调用数。 */
        private int maxCallsPerModelResponse = 4;

        @Min(1)
        @Max(10)
        /** 相同工具和参数组合允许重复调用的次数。 */
        private int maxRepeatedCalls = 2;

        @Min(1)
        @Max(5)
        /** 单个工具调用包含首次执行在内的最大尝试次数。 */
        private int maxAttemptsPerCall = 2;

        @NotNull
        /** 两次工具尝试之间的等待时间。 */
        private Duration retryInterval = Duration.ofMillis(300);

        @Min(1024)
        @Max(262144)
        /** 允许回填给模型的单个工具结果最大字符数。 */
        private int maxResultCharacters = 4096;

        @Min(65536)
        @Max(16777216)
        /** MCP 原始结果最大字节数，仅用于防止异常响应占满进程内存。 */
        private int maxRawResultBytes = 1048576;

        @Min(1024)
        @Max(32768)
        /** 单轮模型请求中所有工具结果合计允许使用的估算 Token 数。 */
        private int maxToolResultTokensPerRequest = 8192;

        @Min(128)
        @Max(8192)
        /** 允许回填给模型的描述或错误信息最大字符数。 */
        private int maxErrorMessageCharacters = 2048;

        /**
         * 校验模型工具调用预算，避免单轮或重复调用配置失控。
         *
         * 校验步骤：1、检查单次模型响应上限；2、检查重复调用上限；
         * 3、确保两者不超过单任务调用上限。
         */
        @AssertTrue(message = "单次模型响应和重复调用上限不能超过单任务工具调用上限")
        public boolean isCallLimitCombinationValid() {
            return maxCallsPerModelResponse <= maxCallsPerTask && maxRepeatedCalls <= maxCallsPerTask;
        }

        /** 1、检查重试间隔非空；2、限制为零到十秒，避免错误配置阻塞执行线程。 */
        @AssertTrue(message = "工具重试间隔必须在零到十秒之间")
        public boolean isRetryIntervalValid() {
            return retryInterval != null && !retryInterval.isNegative()
                && retryInterval.compareTo(Duration.ofSeconds(10)) <= 0;
        }
    }

    /** MCP 工具快照的刷新、陈旧容忍和专用发现线程池配置。 */
    @Getter
    @Setter
    public static class McpToolRegistryProperties {

        @Min(1)
        @Max(3600)
        /** 后台刷新工具列表的间隔，工具发布变更通常不需要秒级更新。 */
        private int refreshIntervalSeconds = 60;

        @Min(0)
        @Max(60)
        /** 服务启动后异步预热前允许增加的随机延迟，避免多实例同时访问 MCP。 */
        private int refreshJitterSeconds = 10;

        @NotNull
        /** 没有本地快照时，首个任务等待工具列表的最长时间。 */
        private Duration initialLoadTimeout = Duration.ofSeconds(2);

        @NotNull
        /** 后台刷新或陈旧快照刷新允许等待 MCP 返回的最长时间。 */
        private Duration refreshTimeout = Duration.ofSeconds(5);

        @NotNull
        /** 刷新失败后，旧工具快照最多允许继续服务的时间。 */
        private Duration maxStaleTime = Duration.ofMinutes(10);

        @Min(1)
        @Max(32)
        /** 工具列表发现线程数，按整批列表调用和 MCP 下游容量控制。 */
        private int workerCount = 2;

        @Min(0)
        @Max(256)
        /** 工具列表发现任务的有界等待队列容量。 */
        private int queueCapacity = 2;

        @NotNull
        /** 工具列表发现任务允许在本地队列等待的最长时间。 */
        private Duration maxQueueWait = Duration.ofMillis(200);

        @NotNull
        /** 服务停止时等待工具列表发现任务完成的最长时间。 */
        private Duration shutdownTimeout = Duration.ofSeconds(30);

        /** 1、限制首个任务等待时间；2、避免 MCP 故障拖住交互链路。 */
        @AssertTrue(message = "MCP 工具列表首次加载超时时间必须在一毫秒到三十秒之间")
        public boolean isInitialLoadTimeoutValid() {
            return isDurationWithin(initialLoadTimeout, Duration.ofMillis(1), Duration.ofSeconds(30));
        }

        /** 1、限制刷新等待时间；2、避免后台刷新长期占用发现线程。 */
        @AssertTrue(message = "MCP 工具列表刷新超时时间必须在一毫秒到两分钟之间")
        public boolean isRefreshTimeoutValid() {
            return isDurationWithin(refreshTimeout, Duration.ofMillis(1), Duration.ofMinutes(2));
        }

        /** 1、确保陈旧容忍时间不小于刷新周期；2、避免正常刷新窗口内误判快照失效。 */
        @AssertTrue(message = "MCP 工具列表最大陈旧时间必须不小于刷新周期")
        public boolean isMaxStaleTimeValid() {
            return maxStaleTime != null
                && !maxStaleTime.isNegative()
                && maxStaleTime.compareTo(Duration.ofSeconds(refreshIntervalSeconds)) >= 0;
        }

        /** 1、检查发现排队时间；2、限制为一毫秒到三十秒。 */
        @AssertTrue(message = "MCP 工具列表发现最大排队时间必须在一毫秒到三十秒之间")
        public boolean isMaxQueueWaitValid() {
            return isDurationWithin(maxQueueWait, Duration.ofMillis(1), Duration.ofSeconds(30));
        }

        /** 1、检查停机等待时间；2、限制为一秒到两分钟。 */
        @AssertTrue(message = "MCP 工具列表发现线程池停机等待时间必须在一秒到两分钟之间")
        public boolean isShutdownTimeoutValid() {
            return isDurationWithin(shutdownTimeout, Duration.ofSeconds(1), Duration.ofMinutes(2));
        }

        /** 1、检查发现并发；2、避免配置的工作线程数不足以承载刷新任务。 */
        @AssertTrue(message = "MCP 工具列表发现线程数必须为正数")
        public boolean isWorkerCountValid() {
            return workerCount > 0;
        }

        /** 1、拒绝空时长；2、按闭区间校验基础设施配置。 */
        private boolean isDurationWithin(Duration value, Duration minimum, Duration maximum) {
            return value != null && value.compareTo(minimum) >= 0 && value.compareTo(maximum) <= 0;
        }
    }

    /** 可信网关身份与本地开发默认身份配置。 */
    @Getter
    @Setter
    public static class UserContextProperties {

        private boolean localDefaultEnabled;

        @NotBlank
        private String localTenantId = "local-tenant";

        @NotBlank
        private String localUserId = "local-user";
    }

    /** 本地评测追踪接口配置，只允许在明确的评测环境打开。 */
    @Getter
    @Setter
    public static class EvaluationProperties {

        /** 是否开放内部评测追踪接口，默认关闭。 */
        private boolean enabled;
    }

    /** Agent 提示词配置，提示词与普通业务参数分离以支持独立灰度、回滚和热更新。 */
    @Getter
    @Setter
    public static class AgentPromptProperties {

        /** 标题模型提示词，独立配置以便单独调整且不污染主任务提示词。 */
        @NotBlank
        private String titleSystemPrompt;

        /** 首条用户消息送入标题模型的最大字符数。 */
        @Min(50)
        @Max(4000)
        private int titleMaxInputCodePoints = 300;

        /** 标题模型最大输出 Token，避免简单任务消耗过多额度。 */
        @Min(8)
        @Max(64)
        private int titleMaxOutputTokens = 24;

        /** 最终标题最大字符数，防止侧栏布局被异常输出撑开。 */
        @Min(6)
        @Max(60)
        private int titleMaxCodePoints = 20;

        @NotBlank
        private String knowledgeSystemPrompt;

        @NotBlank
        private String problemSystemPrompt;

        /** 按会话模式选择提示词，保证实际使用内容与模式及审计记录保持一致。 */
        public String getSystemPrompt(ConversationMode mode) {
            return mode == ConversationMode.KNOWLEDGE ? knowledgeSystemPrompt : problemSystemPrompt;
        }
    }
}
