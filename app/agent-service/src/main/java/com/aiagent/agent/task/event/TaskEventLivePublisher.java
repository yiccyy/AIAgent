package com.aiagent.agent.task.event;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.Map;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

/**
 * 任务事件实时发布器。
 *
 * <p>实时连接使用进程内事件通道，Redis Stream 仍由任务事件服务负责
 * 持久化和断线续传。</p>
 */
@Component
public class TaskEventLivePublisher {

    private static final int LIVE_EVENT_REPLAY_LIMIT = 1024;
    private static final Duration EMIT_RETRY_TIMEOUT = Duration.ofMillis(100);

    private final Map<String, Sinks.Many<TaskStreamEvent>> channels = new ConcurrentHashMap<>();
    private final Map<String, CopyOnWriteArrayList<Consumer<TaskStreamEvent>>> listeners = new ConcurrentHashMap<>();

    /**
     * 订阅步骤：1、创建任务级事件通道；2、注册当前 SSE 连接；
     * 3、按事件产生顺序接收实时事件。
     *
     * <p>保留有限重放窗口是为了覆盖 HTTP 连接建立和任务执行启动之间的短暂竞态，
     * 更早事件由 Redis Stream 负责恢复，避免无限缓存占用进程内存。</p>
     */
    public Flux<TaskStreamEvent> subscribeReactive(String taskId) {
        return getOrCreateChannel(taskId).asFlux();
    }

    /**
     * 注册一个事件监听器，供事件响应层接收任务事件。
     *
     * <p>返回的订阅对象只负责移除监听器，不会取消任务执行；客户端断开与任务执行
     * 相互独立。</p>
     */
    public TaskEventSubscription subscribe(String taskId, Consumer<TaskStreamEvent> listener) {
        getOrCreateChannel(taskId);
        listeners.computeIfAbsent(taskId, ignored -> new CopyOnWriteArrayList<>()).add(listener);
        return () -> removeListener(taskId, listener);
    }

    /** 判断任务是否仍有本机实时执行通道，帮助重复请求直接接收当前任务进度。 */
    public boolean hasChannel(String taskId) {
        return channels.containsKey(taskId);
    }

    /**
     * 发布步骤：1、向当前连接发送事件；2、任务终态后关闭通道；
     * 3、释放任务级内存资源。
     *
     * <p>事件已经先写入可靠存储，实时通道发送失败时不阻断任务执行，
     * 客户端可通过事件续传补齐。</p>
     */
    public void publish(TaskStreamEvent event) {
        Sinks.Many<TaskStreamEvent> channel = channels.get(event.event().getTaskId());
        if (channel != null) {
            channel.emitNext(event, Sinks.EmitFailureHandler.busyLooping(EMIT_RETRY_TIMEOUT));
        }
        notifyListeners(event);
        if (isTerminal(event)) {
            if (channel != null) {
                channel.emitComplete(Sinks.EmitFailureHandler.FAIL_FAST);
                channels.remove(event.event().getTaskId(), channel);
            }
            listeners.remove(event.event().getTaskId());
        }
    }

    /** 1、服务停止时关闭所有实时通道；2、释放连接和任务事件缓存。 */
    @PreDestroy
    public void close() {
        channels.values().forEach(channel -> channel.emitComplete(Sinks.EmitFailureHandler.FAIL_FAST));
        channels.clear();
        listeners.clear();
    }

    private Sinks.Many<TaskStreamEvent> getOrCreateChannel(String taskId) {
        return channels.computeIfAbsent(taskId,
            ignored -> Sinks.many().replay().limit(LIVE_EVENT_REPLAY_LIMIT));
    }

    /** 1、识别完成事件；2、识别失败事件；3、其他事件保持实时通道开放。 */
    private boolean isTerminal(TaskStreamEvent event) {
        AgentTaskEventType type = event.event().getType();
        return type == AgentTaskEventType.TASK_COMPLETED || type == AgentTaskEventType.TASK_FAILED;
    }

    /** 依次通知当前任务监听器；单个 SSE 连接异常不能影响其他连接和任务执行。 */
    private void notifyListeners(TaskStreamEvent event) {
        List<Consumer<TaskStreamEvent>> currentListeners = listeners.get(event.event().getTaskId());
        if (currentListeners == null) {
            return;
        }
        for (Consumer<TaskStreamEvent> listener : currentListeners) {
            try {
                listener.accept(event);
            } catch (RuntimeException exception) {
                removeListener(event.event().getTaskId(), listener);
            }
        }
    }

    /** 从任务监听列表中移除已经关闭的 SSE 连接。 */
    private void removeListener(String taskId, Consumer<TaskStreamEvent> listener) {
        CopyOnWriteArrayList<Consumer<TaskStreamEvent>> currentListeners = listeners.get(taskId);
        if (currentListeners == null) {
            return;
        }
        currentListeners.remove(listener);
        if (currentListeners.isEmpty()) {
            listeners.remove(taskId, currentListeners);
        }
    }

    /** 普通事件监听器的可关闭引用。 */
    @FunctionalInterface
    public interface TaskEventSubscription extends AutoCloseable {

        @Override
        void close();
    }
}
