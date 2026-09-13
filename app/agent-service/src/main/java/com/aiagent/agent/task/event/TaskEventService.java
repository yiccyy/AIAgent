package com.aiagent.agent.task.event;

import com.aiagent.agent.config.properties.AppProperties.AgentTaskProperties;
import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.common.redis.AgentRedisKeys;
import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.task.entity.AgentEventEntity;
import com.aiagent.agent.task.enums.AgentEventSource;
import com.aiagent.agent.task.enums.AgentEventTargetType;
import com.aiagent.agent.task.enums.AgentEventType;

import java.time.Clock;
import java.time.Instant;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.springframework.scheduling.annotation.Scheduled;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * 使用 Redis Stream 保存二十四小时 SSE 事件并支持 Last-Event-ID 续传。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TaskEventService {

    private static final String DATA_FIELD = "data";
    private static final Duration EVENT_CHECK_INTERVAL = Duration.ofMillis(500);

    private final StringRedisTemplate redisTemplate;
    private final AgentRedisKeys redisKeys;
    private final AgentTaskProperties taskProperties;
    private final ObjectMapper objectMapper;
    private final ConversationMapper conversationMapper;
    private final DatabaseOperationExecutor databaseOperationExecutor;
    private final TransactionTemplate transactionTemplate;
    private final TaskEventLivePublisher livePublisher;
    private final Clock clock;
    private final String publisherId = UUID.randomUUID().toString();

    /** 保存并发布任务事件，使当前连接实时收到进度且断线后可以按事件 ID 续传。 */
    public Mono<TaskStreamEvent> appendEventReactive(String taskId, AgentTaskEvent event) {
        return appendEventReactive(taskId, null, 0, event);
    }

    /** 保存任务事件并保证事件发布具备数据库可靠落点，兼容旧任务直接写 Redis 的场景。
     *
     * 执行步骤：1、优先把事件写入 MySQL 待发布表；2、任务不存在时直接写入 Redis；
     * 3、发布失败由定时补偿任务重试。
     *
     * 为什么任务不存在仍要写 Redis：测试续传、任务创建前的启动事件等场景
     * 只有 Redis 能承载事件，
     * 而数据库执行器对 Callable 的空返回值会转换为空 Mono，必须显式用 switchIfEmpty
     * 承接回退路径。
     */
    public Mono<TaskStreamEvent> appendEventReactive(String taskId, String executorId, long executionVersion,
        AgentTaskEvent event) {
        return Mono.fromCallable(() -> appendEvent(taskId, executorId, executionVersion, event));
    }

    /** 保存并发布一条任务事件，供任务主线按事件顺序调用。 */
    public TaskStreamEvent appendEvent(String taskId, String executorId, long executionVersion,
        AgentTaskEvent event) {
        AgentEventEntity entity = persistTaskEvent(taskId, executorId, executionVersion, event);
        if (entity == null) {
            return appendUntrackedEvent(taskId, event);
        }
        return tryGetPublishPermissionAndPublish(entity);
    }

    /**
     * 在任务状态已经提交后保存并发布终态事件，保证客户端收到结束通知时，
     * 数据库状态已经可查询。
     *
     * <p>执行步骤：1、按任务当前终态分配事件序号；2、写入可靠事件表；
     * 3、发布到 Redis 和实时监听器。</p>
     * <p>终态事件不能携带执行权校验参数，因为任务完成事务会清理当前执行实例。</p>
     */
    public TaskStreamEvent appendTerminalEvent(String taskId, AgentTaskEvent event) {
        return appendEvent(taskId, null, 0, event);
    }

    /** 任务还没有数据库记录时直接写入 Redis，并发布给当前实时订阅者。 */
    private TaskStreamEvent appendUntrackedEvent(String taskId, AgentTaskEvent event) {
        TaskStreamEvent streamEvent = appendToRedis(taskId, event);
        livePublisher.publish(streamEvent);
        return streamEvent;
    }

    /**
     * 功能：尝试取得事件发布权，并立即发布一条待发送事件。
     * 输入：已经保存到数据库待发布表的事件。
     * 输出：发布成功返回带 Redis 编号的事件；发布失败保留数据库状态供定时补偿重试。
     * 执行步骤：1、原子取得发布权；2、增加发布版本；3、写入 Redis；4、标记发布成功。
     */
    private TaskStreamEvent tryGetPublishPermissionAndPublish(AgentEventEntity entity) {
        Instant now = clock.instant();
        int permissionResult = databaseOperationExecutor.execute(() ->
            conversationMapper.tryGetEventPublishPermission(entity.getId(), publisherId,
                now.plusSeconds(10), now));
        if (permissionResult != 1) {
            throw AgentException.conflict("任务事件已被其他实例发布");
        }
        entity.setPublishVersion(entity.getPublishVersion() + 1);
        entity.setPublishExecutorId(publisherId);
        return publishSavedEvent(entity);
    }

    /** 在事务中为事件分配任务内序号，保证事件持久化顺序和执行权校验一致。 */
    private AgentEventEntity persistTaskEvent(String taskId, String executorId, long executionVersion,
        AgentTaskEvent event) {
        return databaseOperationExecutor.execute(() -> transactionTemplate.execute(status -> {
            var task = conversationMapper.lockTask(taskId);
            if (task == null) {
                return null;
            }
            if (executorId != null && (!executorId.equals(task.getCurrentExecutorId())
                || executionVersion != task.getExecutionVersion()
                || !"RUNNING".equals(task.getStatus()))) {
                throw AgentException.conflict("当前实例已经失去任务执行权");
            }
            int changed = conversationMapper.increaseTaskEventSequence(taskId, executorId, executionVersion);
            if (changed != 1) {
                throw AgentException.conflict("任务事件序号分配失败");
            }
            AgentEventEntity entity = new AgentEventEntity();
            entity.setTaskId(taskId);
            entity.setProblemId(task.getProblemId());
            entity.setEventSequence(conversationMapper.findNextEventSequence(taskId) - 1);
            entity.setEventType(AgentEventType.TASK_EVENT);
            entity.setTargetType(AgentEventTargetType.TASK);
            entity.setEventSource(AgentEventSource.HARNESS);
            entity.setEventData(writeEvent(event));
            entity.setPublishStatus("PENDING");
            entity.setCreatedAt(clock.instant());
            conversationMapper.insertAgentEvent(entity);
            return entity;
        }));
    }

    /** 发布已保存事件并更新发布状态，确保 Redis 暂时故障不会造成事件永久丢失。 */
    private TaskStreamEvent publishSavedEvent(AgentEventEntity entity) {
        try {
            // 解析也放进补偿边界，避免事件载荷异常时无法记录失败状态。
            AgentTaskEvent event = readEvent(entity.getEventData());
            TaskStreamEvent saved = appendToRedis(entity.getTaskId(), event);
            markPublished(entity);
            livePublisher.publish(saved);
            return saved;
        } catch (RuntimeException exception) {
            markPublishFailed(entity, exception);
            throw exception;
        }
    }

    /** 注册任务实时订阅，让新建任务可以直接收到任务执行线程产生的事件。 */
    public Flux<TaskStreamEvent> liveEventsReactive(String taskId) {
        return livePublisher.subscribeReactive(taskId);
    }

    /** 注册实时事件监听器，不把 Flux 暴露给任务生命周期主线。 */
    public TaskEventLivePublisher.TaskEventSubscription subscribeLiveEvents(String taskId,
        Consumer<TaskStreamEvent> listener) {
        return livePublisher.subscribe(taskId, listener);
    }

    /** 判断本机是否有任务实时通道，帮助重复请求选择实时接收而不是无效轮询。 */
    public boolean hasLiveEvents(String taskId) {
        return livePublisher.hasChannel(taskId);
    }

    /** 将事件写入 Redis Stream 并刷新保留时间，支持后续 Last-Event-ID 续传。 */
    private TaskStreamEvent appendToRedis(String taskId, AgentTaskEvent event) {
        String key = redisKeys.taskEventsKey(taskId);
        MapRecord<String, String, String> record = StreamRecords.newRecord()
            .in(key).ofMap(Map.of(DATA_FIELD, writeEvent(event)));
        RecordId recordId = redisTemplate.opsForStream().add(record);
        redisTemplate.expire(key, taskProperties.getEventRetention());
        return new TaskStreamEvent(recordId.getValue(), event);
    }

    /** 记录当前发布实例已经完成。 */
    private void markPublished(AgentEventEntity entity) {
        databaseOperationExecutor.execute(() -> {
            transactionTemplate.executeWithoutResult(status -> conversationMapper.markTaskEventPublished(
                entity.getId(), publisherId, entity.getPublishVersion(), clock.instant()));
            return true;
        });
    }

    /** 记录事件发布失败并安排延迟补偿，避免瞬时 Redis 故障导致事件静默丢失。 */
    private void markPublishFailed(AgentEventEntity entity, Throwable exception) {
        String error = exception.getMessage() == null ? "Redis 事件发布失败" : exception.getMessage();
        databaseOperationExecutor.execute(() -> {
            transactionTemplate.executeWithoutResult(status -> conversationMapper.markTaskEventPublishFailed(
                entity.getId(), publisherId, entity.getPublishVersion(), clock.instant().plusSeconds(2),
                error.substring(0, Math.min(error.length(), 1000))));
            return true;
        });
    }

    /** 定期补偿未完成的事件发布，保证多实例环境下事件最终能够进入 Redis Stream。 */
    @Scheduled(fixedDelay = 1000)
    public void publishPendingEvents() {
        try {
            List<AgentEventEntity> pendingEvents = databaseOperationExecutor.execute(
                () -> conversationMapper.listPendingTaskEvents(clock.instant(), 50));
            for (AgentEventEntity event : pendingEvents) {
                tryPublishPendingEvent(event);
            }
        } catch (RuntimeException exception) {
            log.warn("补偿发布任务事件失败，本轮稍后重试", exception);
        }
    }

    /** 补偿一条事件；没有取得发布权时跳过，其他错误记录下一次补偿时间。 */
    private void tryPublishPendingEvent(AgentEventEntity entity) {
        Instant now = clock.instant();
        try {
            int permission = databaseOperationExecutor.execute(() ->
                conversationMapper.tryGetEventPublishPermission(entity.getId(), publisherId,
                    now.plusSeconds(10), now));
            if (permission != 1) {
                return;
            }
            entity.setPublishVersion(entity.getPublishVersion() + 1);
            entity.setPublishExecutorId(publisherId);
            publishSavedEvent(entity);
        } catch (RuntimeException exception) {
            markPublishFailed(entity, exception);
        }
    }

    /** 为断线客户端持续发送历史和新增事件，并通过 Last-Event-ID 避免跨实例重复发送。 */
    public Flux<TaskStreamEvent> resumeEventsReactive(String taskId, String lastEventId) {
        AtomicReference<String> cursor = new AtomicReference<>(normalizeEventId(lastEventId));
        // 起点：定时器；换源：按当前游标读取 Redis；埋点：每条事件推进续传游标。
        Flux<Long> polling = Flux.interval(Duration.ZERO, EVENT_CHECK_INTERVAL);
        return polling.concatMap(ignored -> Flux.fromIterable(readEventsAfter(taskId, cursor.get()))
            .doOnNext(event -> cursor.set(event.id())));
    }

    /** 判断任务是否还有可续传事件，供断线重连流程决定读取事件还是重建最终事件。 */
    public Mono<Boolean> hasSavedEventsReactive(String taskId) {
        return Mono.fromCallable(() -> hasSavedEvents(taskId));
    }

    /** 判断事件是否仍在 Redis 中，供断线续传选择历史事件来源。 */
    public boolean hasSavedEvents(String taskId) {
        return Boolean.TRUE.equals(redisTemplate.hasKey(redisKeys.taskEventsKey(taskId)));
    }

    /** 从指定事件 ID 之后读取一批历史事件，保证续传不会重复发送已确认事件。 */
    private List<TaskStreamEvent> readEventsAfter(String taskId, String lastEventId) {
        String key = redisKeys.taskEventsKey(taskId);
        Range<String> range = Range.open(lastEventId, "+");
        // 起点：Redis Stream；转换：把 Redis 记录转换成客户端可以识别的任务事件。
        return redisTemplate.opsForStream().range(key, range).stream().map(this::toTaskStreamEvent).toList();
    }

    /** 将 Redis Stream 记录还原为带事件 ID 的任务流事件。 */
    private TaskStreamEvent toTaskStreamEvent(MapRecord<String, Object, Object> record) {
        String json = String.valueOf(record.getValue().get(DATA_FIELD));
        try {
            AgentTaskEvent event = objectMapper.readValue(json, AgentTaskEvent.class);
            return new TaskStreamEvent(record.getId().getValue(), event);
        } catch (JacksonException exception) {
            throw new IllegalStateException("任务事件解析失败", exception);
        }
    }

    /** 将任务事件序列化为 Redis 数据，并阻止无法可靠反序列化的事件进入事件流。 */
    private String writeEvent(AgentTaskEvent event) {
        try {
            return objectMapper.writeValueAsString(event);
        } catch (JacksonException exception) {
            throw new IllegalStateException("任务事件序列化失败", exception);
        }
    }

    /** 将数据库待发布事件解析回业务事件，解析失败时保留补偿机会。 */
    private AgentTaskEvent readEvent(String value) {
        try {
            return objectMapper.readValue(value, AgentTaskEvent.class);
        } catch (JacksonException exception) {
            throw new IllegalStateException("任务事件解析失败", exception);
        }
    }

    /** 规范化客户端提供的事件游标，确保缺省或非法游标不会破坏续传顺序。 */
    private String normalizeEventId(String eventId) {
        return eventId == null || eventId.isBlank() ? RecordId.of("0-0").getValue() : eventId.trim();
    }
}
