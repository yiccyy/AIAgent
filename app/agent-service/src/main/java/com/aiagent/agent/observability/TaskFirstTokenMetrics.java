package com.aiagent.agent.observability;

import com.aiagent.agent.conversation.enums.ConversationMode;
import com.aiagent.agent.task.event.AgentTaskEvent;
import com.aiagent.agent.task.event.AgentTaskEventType;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import com.aiagent.agent.config.properties.AppProperties.AgentTaskProperties;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/**
 * 统计任务从服务端接收请求到首段可见回答成功写入 SSE 的耗时。
 *
 * <p>执行步骤：1、任务创建前保存请求单调时钟；2、首段可见文本写入 SSE 后记录 TTFT；
 * 3、问题排查首先排除普通闲聊；4、SSE终态送达或事件窗口淘汰后仍无回答时记录缺失。</p>
 *
 * <p>为什么在 SSE 成功写入后结束计时：模型产生文本不等于用户连接已经收到数据，
 * 把终点放在响应层可以覆盖任务排队、上下文构建、知识检索、模型生成和
 * 服务端事件发送。</p>
 */
@Component
public class TaskFirstTokenMetrics {

    static final String TTFT_METRIC_NAME = "app.agent.task.ttft";
    static final String STARTED_METRIC_NAME = "app.agent.task.ttft.started";
    static final String MISSING_METRIC_NAME = "app.agent.task.ttft.missing";
    static final String EXCLUDED_METRIC_NAME = "app.agent.task.ttft.excluded";
    private static final String CHAT_REASON_TAG = "chat";

    private final Cache<String, PendingMeasurement> measurements;
    private final Map<String, PendingMeasurement> pendingMeasurements;
    private final Map<ConversationMode, ModeMetrics> metricsByMode = new EnumMap<>(ConversationMode.class);
    private final Counter problemChatExcludedCounter;
    private com.aiagent.agent.observability.management.RuntimeObservationRecorder observation;

    /** 启用管理观测后保存首段事实，已有直方图仍保持原统计口径。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setObservation(com.aiagent.agent.observability.management.RuntimeObservationRecorder value) {
        observation = value;
    }

    /** 注册可跨实例聚合的直方图和完整性计数器。 */
    public TaskFirstTokenMetrics(MeterRegistry meterRegistry) {
        this(meterRegistry, new AgentTaskProperties());
    }

    /** 测量有效期与事件可重放窗口一致，容量由独立基础设施配置限制。 */
    @org.springframework.beans.factory.annotation.Autowired
    public TaskFirstTokenMetrics(MeterRegistry meterRegistry, AgentTaskProperties properties) {
        this(meterRegistry, properties, Ticker.systemTicker());
    }

    /** 注入单调时钟，测试无需真实等待事件保留期。 */
    TaskFirstTokenMetrics(MeterRegistry meterRegistry, AgentTaskProperties properties, Ticker ticker) {
        metricsByMode.put(ConversationMode.KNOWLEDGE,
            createModeMetrics(meterRegistry, ConversationMode.KNOWLEDGE, Duration.ofMinutes(2)));
        // 问题排查可包含多轮模型和工具调用，上限覆盖模型流式超时的最大可配置范围。
        metricsByMode.put(ConversationMode.PROBLEM,
            createModeMetrics(meterRegistry, ConversationMode.PROBLEM, Duration.ofMinutes(15)));
        this.problemChatExcludedCounter = Counter.builder(EXCLUDED_METRIC_NAME)
            .description("不进入问题排查 TTFT 统计的普通闲聊数量")
            .tag("mode", modeTag(ConversationMode.PROBLEM)).tag("reason", CHAT_REASON_TAG)
            .register(meterRegistry);
        measurements = Caffeine.newBuilder().maximumSize(properties.getFirstAnswerPendingLimit())
            .expireAfterWrite(properties.getEventRetention()).ticker(ticker)
            .evictionListener((String key, PendingMeasurement value,
                com.github.benmanes.caffeine.cache.RemovalCause cause) -> recordMissing(value)).build();
        pendingMeasurements = measurements.asMap();
    }

    /**
     * 登记新建任务的请求起点；重复请求不重复统计。
     *
     * @param taskId 任务标识
     * @param mode 会话模式
     * @param requestStartedNanos 请求进入任务生命周期服务时的单调时钟
     */
    public void startTask(String taskId, ConversationMode mode, long requestStartedNanos) {
        if (observation != null) {
            observation.taskStarted(taskId);
        }
        if (mode == null || !metricsByMode.containsKey(mode)) {
            return;
        }
        PendingMeasurement measurement = new PendingMeasurement(mode, requestStartedNanos);
        if (pendingMeasurements.putIfAbsent(taskId, measurement) == null) {
            // 问题模式要等首个非闲聊事件后再计入分母，避免普通闲聊污染完整性指标。
            if (mode == ConversationMode.KNOWLEDGE) {
                metricsByMode.get(mode).startedCounter.increment();
            }
        }
    }

    /** 首段可见文本成功写入 SSE 后记录一次 TTFT，重复事件不会重复计数。 */
    public void recordSentEvent(AgentTaskEvent event) {
        if (event == null) {
            return;
        }
        PendingMeasurement measurement = pendingMeasurements.get(event.getTaskId());
        if (measurement == null) {
            return;
        }
        if (isProblemChat(measurement, event)) {
            excludeProblemChat(event.getTaskId(), measurement);
            return;
        }
        if (!containsVisibleAnswer(event)) {
            return;
        }
        if (!pendingMeasurements.remove(event.getTaskId(), measurement)) {
            return;
        }
        long elapsedNanos = Math.max(0L, System.nanoTime() - measurement.requestStartedNanos);
        ModeMetrics modeMetrics = metricsByMode.get(measurement.mode);
        recordProblemStarted(measurement, modeMetrics);
        modeMetrics.ttftTimer.record(elapsedNanos, TimeUnit.NANOSECONDS);
        if (observation != null) {
            observation.firstAnswer(event.getTaskId(), TimeUnit.NANOSECONDS.toMillis(elapsedNanos));
        }
        HarnessLog.event("TASK_TTFT_RECORDED", event.getTaskId())
            .field("mode", measurement.mode).field("durationMs", TimeUnit.NANOSECONDS.toMillis(elapsedNanos)).info();
    }

    /** 生产者结束不等于SSE已送达；只处理闲聊分类，保留测量给真正的响应发送端。 */
    public void generationFinished(String taskId, AgentTaskEvent terminalEvent) {
        PendingMeasurement measurement = pendingMeasurements.get(taskId);
        if (measurement != null && isProblemChat(measurement, terminalEvent)) {
            excludeProblemChat(taskId, measurement);
        }
    }

    /** 未连接或中断客户端不会永久保留测量，窗口过期或容量淘汰时准确记录一次缺失。 */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 1000)
    public void cleanExpiredMeasurements() {
        measurements.cleanUp();
    }

    /** 淘汰回调只更新内存指标，不执行数据库或工具阻塞调用。 */
    private void recordMissing(PendingMeasurement measurement) {
        if (measurement != null) {
            ModeMetrics modeMetrics = metricsByMode.get(measurement.mode);
            recordProblemStarted(measurement, modeMetrics);
            modeMetrics.missingCounter.increment();
        }
    }

    /** SSE终态成功送达后清理测量，并根据终态排除普通闲聊。 */
    public void finishTask(String taskId, AgentTaskEvent terminalEvent) {
        PendingMeasurement measurement = pendingMeasurements.get(taskId);
        if (measurement == null) {
            return;
        }
        if (isProblemChat(measurement, terminalEvent)) {
            excludeProblemChat(taskId, measurement);
            return;
        }
        if (!pendingMeasurements.remove(taskId, measurement)) {
            return;
        }
        recordMissing(measurement);
    }

    /** 没有终态分类时按非闲聊失败收敛，保证异常路径不残留待测量对象。 */
    public void finishTask(String taskId) {
        finishTask(taskId, null);
    }

    /** 内容增量和携带回答的终态事件都属于用户可见文本。 */
    private boolean containsVisibleAnswer(AgentTaskEvent event) {
        if (event.getType() == AgentTaskEventType.CONTENT_DELTA) {
            return event.getContent() != null && !event.getContent().isBlank();
        }
        boolean terminal = event.getType() == AgentTaskEventType.TASK_COMPLETED
            || event.getType() == AgentTaskEventType.TASK_FAILED;
        return terminal && event.getAnswer() != null && !event.getAnswer().isBlank();
    }

    /** 只使用 Harness 已确认的闲聊标记，不根据文本内容猜测任务类型。 */
    private boolean isProblemChat(PendingMeasurement measurement, AgentTaskEvent event) {
        return measurement.mode == ConversationMode.PROBLEM && event != null
            && Boolean.TRUE.equals(event.getChatResponse());
    }

    /** 原子移除普通闲聊测量，防止多个内容分片重复增加排除计数。 */
    private void excludeProblemChat(String taskId, PendingMeasurement measurement) {
        if (pendingMeasurements.remove(taskId, measurement)) {
            problemChatExcludedCounter.increment();
        }
    }

    /** 问题模式在确认非闲聊后才记录进入统计，知识模式已在启动时记录。 */
    private void recordProblemStarted(PendingMeasurement measurement, ModeMetrics modeMetrics) {
        if (measurement.mode == ConversationMode.PROBLEM) {
            modeMetrics.startedCounter.increment();
        }
    }

    /** 按模式注册固定低基数标签，便于 Prometheus 跨实例聚合。 */
    private ModeMetrics createModeMetrics(MeterRegistry meterRegistry, ConversationMode mode,
        Duration maximumExpectedValue) {
        String tag = modeTag(mode);
        Timer timer = Timer.builder(TTFT_METRIC_NAME)
            .description("任务从请求进入到首段可见回答写入 SSE 的耗时")
            .tag("mode", tag).publishPercentileHistogram()
            .serviceLevelObjectives(serviceLevelObjectives(mode))
            .minimumExpectedValue(Duration.ofMillis(1)).maximumExpectedValue(maximumExpectedValue)
            .register(meterRegistry);
        Counter started = Counter.builder(STARTED_METRIC_NAME).description("进入 TTFT 统计的新建任务数量")
            .tag("mode", tag).register(meterRegistry);
        Counter missing = Counter.builder(MISSING_METRIC_NAME)
            .description("终态前未成功写入可见回答的任务数量")
            .tag("mode", tag).register(meterRegistry);
        return new ModeMetrics(timer, started, missing);
    }

    /** 知识答疑保留短耗时桶，问题排查增加多轮工具调用所需的长耗时桶。 */
    private Duration[] serviceLevelObjectives(ConversationMode mode) {
        if (mode == ConversationMode.KNOWLEDGE) {
            return new Duration[] {Duration.ofMillis(250), Duration.ofMillis(500), Duration.ofSeconds(1),
                Duration.ofSeconds(2), Duration.ofSeconds(3), Duration.ofSeconds(5), Duration.ofSeconds(10),
                Duration.ofSeconds(20), Duration.ofSeconds(30), Duration.ofMinutes(1), Duration.ofMinutes(2)};
        }
        return new Duration[] {Duration.ofMillis(500), Duration.ofSeconds(1), Duration.ofSeconds(2),
            Duration.ofSeconds(3), Duration.ofSeconds(5), Duration.ofSeconds(10), Duration.ofSeconds(20),
            Duration.ofSeconds(30), Duration.ofMinutes(1), Duration.ofMinutes(2), Duration.ofMinutes(3),
            Duration.ofMinutes(5), Duration.ofMinutes(10), Duration.ofMinutes(15)};
    }

    private String modeTag(ConversationMode mode) {
        return mode.name().toLowerCase(Locale.ROOT);
    }

    /** 保存单个任务的单调时钟起点，避免系统时间调整影响耗时。 */
    private static final class PendingMeasurement {

        private final ConversationMode mode;
        private final long requestStartedNanos;

        private PendingMeasurement(ConversationMode mode, long requestStartedNanos) {
            this.mode = mode;
            this.requestStartedNanos = requestStartedNanos;
        }
    }

    /** 保存单个低基数模式的直方图和完整性计数器。 */
    private static final class ModeMetrics {

        private final Timer ttftTimer;
        private final Counter startedCounter;
        private final Counter missingCounter;

        private ModeMetrics(Timer ttftTimer, Counter startedCounter, Counter missingCounter) {
            this.ttftTimer = ttftTimer;
            this.startedCounter = startedCounter;
            this.missingCounter = missingCounter;
        }
    }
}
