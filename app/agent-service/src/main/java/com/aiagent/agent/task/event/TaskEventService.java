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
import org.springframework.scheduling.annotation.Scheduled;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import reactor.core.publisher.Flux;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * 先在 MySQL 保存任务事件，再向 Redis Stream 投递二十四小时 SSE 副本。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TaskEventService {

    private static final String DATA_FIELD = "data";
    private static final Duration EVENT_READ_TIMEOUT = Duration.ofSeconds(5);

    private final StringRedisTemplate redisTemplate;
    private final ReactiveStringRedisTemplate reactiveRedisTemplate;
    private final AgentRedisKeys redisKeys;
    private final AgentTaskProperties taskProperties;
    private final ObjectMapper objectMapper;
    private final ConversationMapper conversationMapper;
    private final DatabaseOperationExecutor databaseOperationExecutor;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    private final TaskEventPublishScheduler publishScheduler;
    private final String publisherId = UUID.randomUUID().toString();

    /** 1、事务内保存事件；2、触发异步发布；Redis 故障不能中断模型和工具循环。 */
    public void appendEvent(String taskId, String executorId, long executionVersion,
        AgentTaskEvent event) {
        AgentEventEntity entity = persistTaskEvent(taskId, executorId, executionVersion, event);
        publishScheduler.submit(entity.getTaskId(), () -> publishTaskEvents(entity.getTaskId()));
    }

    /**
     * 在任务状态已经提交后保存并发布终态事件，保证客户端收到结束通知时，
     * 数据库状态已经可查询。
     *
     * <p>执行步骤：1、按任务当前终态分配事件序号；2、写入可靠事件表；
     * 3、异步发布到 Redis Stream，供独立事件接口读取。</p>
     * <p>终态事件不能携带执行权校验参数，因为任务完成事务会清理当前执行实例。</p>
     */
    public void appendTerminalEvent(String taskId, AgentTaskEvent event) {
        appendEvent(taskId, null, 0, event);
    }

    /** 1、按任务序号查找最早未发布事件；2、取得发布权；3、顺序发布直至没有可发布事件。 */
    private void publishTaskEvents(String taskId) {
        while (true) {
            AgentEventEntity entity = databaseOperationExecutor.execute(
                () -> conversationMapper.findFirstUnpublishedTaskEvent(taskId));
            if (entity == null || !tryPublishEvent(entity)) {
                return;
            }
        }
    }

    /** 先取得数据库发布权，再向 Redis 写入；失败由持久化补偿负责重试。 */
    private boolean tryPublishEvent(AgentEventEntity entity) {
        Instant now = clock.instant();
        int permissionResult = databaseOperationExecutor.execute(() ->
            conversationMapper.tryGetEventPublishPermission(entity.getId(), publisherId,
                now.plusSeconds(10), now));
        if (permissionResult != 1) {
            return false;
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
                throw AgentException.notFound("任务不存在，不能保存运行事件");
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

    /** 发布已保存事件并更新状态；失败留在数据库等待下一次补偿。 */
    private boolean publishSavedEvent(AgentEventEntity entity) {
        try {
            // 解析也放进补偿边界，避免事件载荷异常时无法记录失败状态。
            AgentTaskEvent event = readEvent(entity.getEventData());
            appendToRedis(entity.getTaskId(), event, entity.getEventSequence());
            markPublished(entity);
            return true;
        } catch (RuntimeException exception) {
            try {
                markPublishFailed(entity, exception);
            } catch (RuntimeException markException) {
                log.warn("事件发布失败状态保存失败，等待租约到期补偿，eventId={}", entity.getId(), markException);
            }
            log.warn("任务事件暂时无法发布，eventId={}，taskId={}", entity.getId(), entity.getTaskId(), exception);
            return false;
        }
    }

    /** 给已持久化事件附加稳定序号。
     * 发布补偿不会让客户端重复处理同一业务事件。 */
    private void appendToRedis(String taskId, AgentTaskEvent event, Long eventSequence) {
        String key = redisKeys.taskEventsKey(taskId);
        AgentTaskEvent savedEvent = eventSequence == null ? event
            : event.toBuilder().eventSequence(eventSequence).build();
        MapRecord<String, String, String> record = StreamRecords.newRecord()
            .in(key).ofMap(Map.of(DATA_FIELD, writeEvent(savedEvent)));
        redisTemplate.opsForStream().add(record);
        redisTemplate.expire(key, taskProperties.getEventRetention());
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

    /** 定期扫描未发布事件，实例重启或发布队列满后仍能继续投递。 */
    @Scheduled(fixedDelay = 1000)
    public void publishPendingEvents() {
        try {
            List<AgentEventEntity> pendingEvents = databaseOperationExecutor.execute(
                () -> conversationMapper.listPendingTaskEvents(clock.instant(), 50));
            pendingEvents.stream().map(AgentEventEntity::getTaskId).distinct()
                .forEach(taskId -> publishScheduler.submit(taskId, () -> publishTaskEvents(taskId)));
        } catch (RuntimeException exception) {
            log.warn("补偿发布任务事件失败，本轮稍后重试", exception);
        }
    }

    /**
     * 1、从游标后读取历史事件；2、无新事件时由 Redis 阻塞等待；
     * 3、到期后继续等待，避免轮询延迟。
     */
    public Flux<TaskStreamEvent> resumeEventsReactive(String taskId, String lastEventId) {
        AtomicReference<String> cursor = new AtomicReference<>(normalizeEventId(lastEventId));
        String key = redisKeys.taskEventsKey(taskId);
        // 使用实际事件 ID 而非 latest，断线重连与读写竞态时不会漏掉刚写入的事件。
        return Flux.defer(() -> reactiveRedisTemplate.opsForStream()
            .read(StreamReadOptions.empty().block(EVENT_READ_TIMEOUT),
                StreamOffset.create(key, ReadOffset.from(cursor.get())))
            .map(this::toTaskStreamEvent)
            .doOnNext(event -> cursor.set(event.id())))
            .repeat();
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
