package com.aiagent.agent.observability;

import static org.assertj.core.api.Assertions.assertThat;

import com.aiagent.agent.conversation.enums.ConversationMode;
import com.aiagent.agent.task.event.AgentTaskEvent;
import com.aiagent.agent.task.enums.TaskOutcome;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class TaskFirstTokenMetricsTests {

    /** 模型已结束但SSE尚未送出时，不得把后续真实回答提前判为缺失。 */
    @Test
    void generationFinishMustNotRemovePendingDeliveryMeasurement() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        TaskFirstTokenMetrics metrics = new TaskFirstTokenMetrics(registry);
        metrics.startTask("delivery-race", ConversationMode.PROBLEM, System.nanoTime());
        metrics.generationFinished("delivery-race", null);
        assertThat(counter(registry, TaskFirstTokenMetrics.MISSING_METRIC_NAME, "problem")).isZero();
        metrics.recordSentEvent(AgentTaskEvent.contentDelta("delivery-race", "最终回答"));
        metrics.finishTask("delivery-race");
        assertThat(timer(registry, "problem").count()).isEqualTo(1);
        assertThat(counter(registry, TaskFirstTokenMetrics.MISSING_METRIC_NAME, "problem")).isZero();
    }

    /** 未连接客户端按有界容量和事件窗口淘汰，每个请求只记一次缺失，无需等待真实时间。 */
    @Test
    void abandonedMeasurementsAreBoundedAndExpireOnce() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        var properties = new com.aiagent.agent.config.properties.AppProperties.AgentTaskProperties();
        properties.setEventRetention(java.time.Duration.ofSeconds(10));
        properties.setFirstAnswerPendingLimit(1);
        var clock = new java.util.concurrent.atomic.AtomicLong();
        TaskFirstTokenMetrics metrics = new TaskFirstTokenMetrics(registry, properties, clock::get);
        metrics.startTask("abandoned-1", ConversationMode.KNOWLEDGE, 0);
        metrics.startTask("abandoned-2", ConversationMode.KNOWLEDGE, 0);
        metrics.cleanExpiredMeasurements();
        assertThat(counter(registry, TaskFirstTokenMetrics.MISSING_METRIC_NAME, "knowledge")).isEqualTo(1D);
        clock.set(TimeUnit.SECONDS.toNanos(11));
        metrics.cleanExpiredMeasurements();
        metrics.cleanExpiredMeasurements();
        assertThat(counter(registry, TaskFirstTokenMetrics.MISSING_METRIC_NAME, "knowledge")).isEqualTo(2D);
    }

    @Test
    void shouldRecordKnowledgeTtftOnlyOnceAfterVisibleTextIsSent() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        TaskFirstTokenMetrics metrics = new TaskFirstTokenMetrics(registry);
        long startedNanos = System.nanoTime() - TimeUnit.SECONDS.toNanos(2);

        metrics.startTask("task-1", ConversationMode.KNOWLEDGE, startedNanos);
        metrics.recordSentEvent(AgentTaskEvent.stageChanged("task-1", "正在检索知识库"));
        metrics.recordSentEvent(AgentTaskEvent.contentDelta("task-1", "回答"));
        metrics.recordSentEvent(AgentTaskEvent.contentDelta("task-1", "后续内容"));
        metrics.finishTask("task-1");

        Timer timer = registry.get(TaskFirstTokenMetrics.TTFT_METRIC_NAME)
            .tag("mode", "knowledge").timer();
        assertThat(timer.count()).isEqualTo(1);
        assertThat(timer.totalTime(TimeUnit.SECONDS)).isGreaterThanOrEqualTo(2D);
        assertThat(counter(registry, TaskFirstTokenMetrics.STARTED_METRIC_NAME, "knowledge")).isEqualTo(1D);
        assertThat(counter(registry, TaskFirstTokenMetrics.MISSING_METRIC_NAME, "knowledge")).isZero();
    }

    @Test
    void shouldCountMissingFirstTokenWhenKnowledgeTaskFinishesWithoutAnswer() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        TaskFirstTokenMetrics metrics = new TaskFirstTokenMetrics(registry);

        metrics.startTask("task-2", ConversationMode.KNOWLEDGE, System.nanoTime());
        metrics.finishTask("task-2");
        metrics.finishTask("task-2");

        assertThat(counter(registry, TaskFirstTokenMetrics.STARTED_METRIC_NAME, "knowledge")).isEqualTo(1D);
        assertThat(counter(registry, TaskFirstTokenMetrics.MISSING_METRIC_NAME, "knowledge")).isEqualTo(1D);
        assertThat(registry.get(TaskFirstTokenMetrics.TTFT_METRIC_NAME)
            .tag("mode", "knowledge").timer().count()).isZero();
    }

    @Test
    void shouldRecordProblemTtftOnlyOnceAfterNonChatAnswerIsSent() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        TaskFirstTokenMetrics metrics = new TaskFirstTokenMetrics(registry);
        long startedNanos = System.nanoTime() - TimeUnit.SECONDS.toNanos(3);

        metrics.startTask("task-3", ConversationMode.PROBLEM, startedNanos);
        metrics.recordSentEvent(AgentTaskEvent.stageChanged("task-3", "正在执行排查"));
        metrics.recordSentEvent(AgentTaskEvent.contentDelta("task-3", "排查回答"));
        metrics.recordSentEvent(AgentTaskEvent.contentDelta("task-3", "后续回答"));
        metrics.finishTask("task-3");

        Timer timer = timer(registry, "problem");
        assertThat(timer.count()).isEqualTo(1);
        assertThat(timer.totalTime(TimeUnit.SECONDS)).isGreaterThanOrEqualTo(3D);
        assertThat(counter(registry, TaskFirstTokenMetrics.STARTED_METRIC_NAME, "problem")).isEqualTo(1D);
        assertThat(counter(registry, TaskFirstTokenMetrics.MISSING_METRIC_NAME, "problem")).isZero();
    }

    @Test
    void shouldExcludeStreamingProblemChatBeforeTerminalEvent() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        TaskFirstTokenMetrics metrics = new TaskFirstTokenMetrics(registry);

        metrics.startTask("task-4", ConversationMode.PROBLEM, System.nanoTime());
        metrics.recordSentEvent(AgentTaskEvent.contentDelta("task-4", "你好", "正在生成回复", true));
        metrics.recordSentEvent(AgentTaskEvent.chatCompleted("task-4", "你好", 1, 10L));
        metrics.finishTask("task-4", AgentTaskEvent.chatCompleted("task-4", "你好", 1, 10L));

        assertThat(timer(registry, "problem").count()).isZero();
        assertThat(counter(registry, TaskFirstTokenMetrics.STARTED_METRIC_NAME, "problem")).isZero();
        assertThat(counter(registry, TaskFirstTokenMetrics.MISSING_METRIC_NAME, "problem")).isZero();
        assertThat(excludedCounter(registry)).isEqualTo(1D);
    }

    @Test
    void shouldExcludeProblemChatWhenOnlyTerminalAnswerIsSent() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        TaskFirstTokenMetrics metrics = new TaskFirstTokenMetrics(registry);
        AgentTaskEvent chatCompleted = AgentTaskEvent.chatCompleted("task-5", "你好", 1, 10L);

        metrics.startTask("task-5", ConversationMode.PROBLEM, System.nanoTime());
        metrics.recordSentEvent(chatCompleted);
        metrics.finishTask("task-5", chatCompleted);

        assertThat(timer(registry, "problem").count()).isZero();
        assertThat(counter(registry, TaskFirstTokenMetrics.STARTED_METRIC_NAME, "problem")).isZero();
        assertThat(counter(registry, TaskFirstTokenMetrics.MISSING_METRIC_NAME, "problem")).isZero();
        assertThat(excludedCounter(registry)).isEqualTo(1D);
    }

    @Test
    void shouldExcludeProblemChatWhenSseDisconnectsBeforeAnswerIsSent() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        TaskFirstTokenMetrics metrics = new TaskFirstTokenMetrics(registry);
        AgentTaskEvent chatCompleted = AgentTaskEvent.chatCompleted("task-5-disconnected", "你好", 1, 10L);

        metrics.startTask("task-5-disconnected", ConversationMode.PROBLEM, System.nanoTime());
        metrics.finishTask("task-5-disconnected", chatCompleted);

        assertThat(timer(registry, "problem").count()).isZero();
        assertThat(counter(registry, TaskFirstTokenMetrics.STARTED_METRIC_NAME, "problem")).isZero();
        assertThat(counter(registry, TaskFirstTokenMetrics.MISSING_METRIC_NAME, "problem")).isZero();
        assertThat(excludedCounter(registry)).isEqualTo(1D);
    }

    @Test
    void shouldCountProblemFailureWithoutAnswerAsMissing() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        TaskFirstTokenMetrics metrics = new TaskFirstTokenMetrics(registry);
        AgentTaskEvent failed = AgentTaskEvent.taskFailed("task-6", "TASK_CANCELLED", "任务已取消");

        metrics.startTask("task-6", ConversationMode.PROBLEM, System.nanoTime());
        metrics.recordSentEvent(failed);
        metrics.finishTask("task-6", failed);
        metrics.finishTask("task-6", failed);

        assertThat(timer(registry, "problem").count()).isZero();
        assertThat(counter(registry, TaskFirstTokenMetrics.STARTED_METRIC_NAME, "problem")).isEqualTo(1D);
        assertThat(counter(registry, TaskFirstTokenMetrics.MISSING_METRIC_NAME, "problem")).isEqualTo(1D);
        assertThat(excludedCounter(registry)).isZero();
    }

    @Test
    void shouldRecordProblemTerminalAnswerWhenNoContentDeltaWasSent() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        TaskFirstTokenMetrics metrics = new TaskFirstTokenMetrics(registry);
        AgentTaskEvent completed = AgentTaskEvent.taskCompleted("task-7", "排查结论", 2, List.of(),
            100L, TaskOutcome.UNABLE_TO_CONFIRM, null);

        metrics.startTask("task-7", ConversationMode.PROBLEM,
            System.nanoTime() - TimeUnit.SECONDS.toNanos(1));
        metrics.recordSentEvent(completed);
        metrics.finishTask("task-7", completed);

        assertThat(timer(registry, "problem").count()).isEqualTo(1);
        assertThat(counter(registry, TaskFirstTokenMetrics.STARTED_METRIC_NAME, "problem")).isEqualTo(1D);
        assertThat(counter(registry, TaskFirstTokenMetrics.MISSING_METRIC_NAME, "problem")).isZero();
    }

    /** 读取带固定模式标签的计数器，保持断言口径一致。 */
    private double counter(SimpleMeterRegistry registry, String name, String mode) {
        Counter counter = registry.get(name).tag("mode", mode).counter();
        return counter.count();
    }

    private double excludedCounter(SimpleMeterRegistry registry) {
        return registry.get(TaskFirstTokenMetrics.EXCLUDED_METRIC_NAME)
            .tag("mode", "problem").tag("reason", "chat").counter().count();
    }

    private Timer timer(SimpleMeterRegistry registry, String mode) {
        return registry.get(TaskFirstTokenMetrics.TTFT_METRIC_NAME).tag("mode", mode).timer();
    }
}
