package com.aiagent.agent.task.service;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.observability.TimeConsistencyMonitor;
import com.aiagent.agent.problem.entity.EvidenceEntity;
import com.aiagent.agent.task.api.TaskTimelineResponse;
import com.aiagent.agent.task.api.TaskTimelineStepResponse;
import com.aiagent.agent.task.api.TaskSummaryResponse;
import com.aiagent.agent.task.entity.AgentEventEntity;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.entity.ToolExecutionEntity;
import com.aiagent.agent.task.event.AgentTaskEvent;
import com.aiagent.agent.task.event.AgentTaskEventType;
import com.aiagent.agent.task.event.ToolExecutionResponse;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * 查询排障任务及其取消状态。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AgentTaskQueryService {

    private final ConversationMapper conversationMapper;
    private final DatabaseOperationExecutor databaseOperationExecutor;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final TimeConsistencyMonitor timeConsistencyMonitor;

    /** 1、按当前用户查询任务；2、不存在时返回未找到。 */
    public Mono<AgentTaskEntity> getOwnedTaskReactive(UserRequestContext userContext, String taskId) {
        return databaseOperationExecutor.executeReactive(() -> {
            AgentTaskEntity task = conversationMapper.findTask(
                taskId, userContext.tenantId(), userContext.userId());
            if (task == null) {
                throw AgentException.notFound("任务不存在");
            }
            return task;
        });
    }

    /** 读取当前用户拥有的任务，供事件续传入口使用。 */
    public AgentTaskEntity getOwnedTask(UserRequestContext userContext, String taskId) {
        return databaseOperationExecutor.execute(() -> {
            AgentTaskEntity task = conversationMapper.findTask(taskId, userContext.tenantId(), userContext.userId());
            if (task == null) {
                throw AgentException.notFound("任务不存在");
            }
            return task;
        });
    }

    /** 1、确认会话属于当前用户；2、按重复请求标识查询已有任务。 */
    public Mono<Optional<AgentTaskEntity>> findExistingTaskReactive(UserRequestContext userContext,
        String conversationId, String idempotencyKey) {
        return databaseOperationExecutor.executeReactive(() -> {
            ensureConversationOwner(userContext, conversationId);
            return Optional.ofNullable(conversationMapper.findTaskByIdempotency(
                conversationId, idempotencyKey));
        });
    }

    /** 按幂等键查询任务，保证同一请求不会重复创建任务。 */
    public Optional<AgentTaskEntity> findExistingTask(UserRequestContext userContext,
        String conversationId, String idempotencyKey) {
        return databaseOperationExecutor.execute(() -> {
            ensureConversationOwner(userContext, conversationId);
            return Optional.ofNullable(conversationMapper.findTaskByIdempotency(conversationId, idempotencyKey));
        });
    }

    /**
     * 查询会话内每轮任务的历史摘要。
     *
     * 执行步骤：1、验证会话所有权；2、批量读取任务和事件；
     * 3、按 taskId 汇总阶段并计算耗时。
     * 为什么批量读取：历史消息会关联多轮任务，逐任务查询会造成 N+1 数据库访问。
     */
    public Mono<List<TaskSummaryResponse>> listOwnedTaskSummariesReactive(UserRequestContext userContext,
        String conversationId, int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        return databaseOperationExecutor.executeReactive(() -> {
            ensureConversationOwner(userContext, conversationId);
            List<AgentTaskEntity> tasks = List.copyOf(conversationMapper.listTasks(
                conversationId, userContext.tenantId(), userContext.userId(), safeLimit));
            if (tasks.isEmpty()) {
                return List.of();
            }
            List<String> taskIds = tasks.stream().map(AgentTaskEntity::getId).toList();
            List<AgentEventEntity> events = conversationMapper.listTaskEvents(taskIds);
            Map<String, List<String>> stagesByTask = collectStages(events);
            Map<String, Long> thinkingElapsedByTask = collectThinkingElapsedMillis(tasks, events);
            Instant now = clock.instant();
            observeTaskTimes(tasks, now);
            return tasks.stream().map(task -> TaskSummaryResponse.from(task,
                stagesByTask.getOrDefault(task.getId(), List.of()), now,
                thinkingElapsedByTask.getOrDefault(task.getId(), TaskSummaryResponse.resolveElapsedMillis(task, now))
            )).toList();
        });
    }

    /** 读取会话内任务摘要，批量读取事件避免 N+1 查询。 */
    public List<TaskSummaryResponse> listOwnedTaskSummaries(UserRequestContext userContext,
        String conversationId, int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        return databaseOperationExecutor.execute(() -> {
            ensureConversationOwner(userContext, conversationId);
            List<AgentTaskEntity> tasks = List.copyOf(conversationMapper.listTasks(
                conversationId, userContext.tenantId(), userContext.userId(), safeLimit));
            if (tasks.isEmpty()) {
                return List.of();
            }
            List<String> taskIds = tasks.stream().map(AgentTaskEntity::getId).toList();
            List<AgentEventEntity> events = conversationMapper.listTaskEvents(taskIds);
            Map<String, List<String>> stagesByTask = collectStages(events);
            Map<String, Long> thinkingElapsedByTask = collectThinkingElapsedMillis(tasks, events);
            Instant now = clock.instant();
            observeTaskTimes(tasks, now);
            return tasks.stream().map(task -> TaskSummaryResponse.from(task,
                stagesByTask.getOrDefault(task.getId(), List.of()), now,
                thinkingElapsedByTask.getOrDefault(task.getId(), TaskSummaryResponse.resolveElapsedMillis(task, now))
            )).toList();
        });
    }

    /**
     * 查询单个任务的用户展示时间线。
     *
     * 执行步骤：1、校验任务所有权；2、批量读取事件、工具和证据；
     * 3、在内存中按阶段聚合；4、只返回安全摘要。
     * 为什么按需查询：会话列表只需要耗时摘要，展开时才读取工具详情。
     */
    public Mono<TaskTimelineResponse> getOwnedTaskTimelineReactive(UserRequestContext userContext, String taskId) {
        return databaseOperationExecutor.executeReactive(() -> {
            AgentTaskEntity task = conversationMapper.findTask(
                taskId, userContext.tenantId(), userContext.userId());
            if (task == null) {
                throw AgentException.notFound("任务不存在");
            }
            List<AgentEventEntity> events = conversationMapper.listTaskEvents(List.of(taskId));
            List<ToolExecutionEntity> tools = conversationMapper.listToolExecutions(taskId);
            List<EvidenceEntity> evidence = conversationMapper.listEvidence(taskId);
            Instant now = clock.instant();
            observeTaskTimes(List.of(task), now);
            return buildTimeline(task, events, tools, evidence, now);
        });
    }

    /** 读取任务时间线，返回内容与兼容接口保持一致。 */
    public TaskTimelineResponse getOwnedTaskTimeline(UserRequestContext userContext, String taskId) {
        return databaseOperationExecutor.execute(() -> {
            AgentTaskEntity task = conversationMapper.findTask(taskId, userContext.tenantId(), userContext.userId());
            if (task == null) {
                throw AgentException.notFound("任务不存在");
            }
            List<AgentEventEntity> events = conversationMapper.listTaskEvents(List.of(taskId));
            List<ToolExecutionEntity> tools = conversationMapper.listToolExecutions(taskId);
            List<EvidenceEntity> evidence = conversationMapper.listEvidence(taskId);
            Instant now = clock.instant();
            observeTaskTimes(List.of(task), now);
            return buildTimeline(task, events, tools, evidence, now);
        });
    }

    /** 1、查询心跳或执行租约超时的任务；2、限制每批最多一百条。 */
    public Mono<List<AgentTaskEntity>> findUnresponsiveTasksReactive() {
        return databaseOperationExecutor.executeReactive(() -> List.copyOf(
            conversationMapper.listUnresponsiveTasks(clock.instant(), 100)));
    }

    /** 查询失联任务，供定时任务直接按普通循环处理。 */
    public List<AgentTaskEntity> findUnresponsiveTasks() {
        return databaseOperationExecutor.execute(() -> List.copyOf(
            conversationMapper.listUnresponsiveTasks(clock.instant(), 100)));
    }

    /** 1、读取数据库取消标记；2、任务不存在或已结束时按未请求处理。 */
    public Mono<Boolean> isCancellationRequestedReactive(String taskId) {
        return databaseOperationExecutor.executeReactive(() -> Boolean.TRUE.equals(
            conversationMapper.isTaskCancellationRequested(taskId)));
    }

    /** 读取取消标记，主循环在每轮开始前检查一次。 */
    public boolean isCancellationRequested(String taskId) {
        return databaseOperationExecutor.execute(() -> Boolean.TRUE.equals(
            conversationMapper.isTaskCancellationRequested(taskId)));
    }

    /** 1、按当前用户查询会话；2、不暴露其他用户的数据是否存在。 */
    private void ensureConversationOwner(UserRequestContext userContext, String conversationId) {
        if (conversationMapper.findConversation(conversationId,
            userContext.tenantId(), userContext.userId()) == null) {
            throw AgentException.notFound("会话不存在");
        }
    }

    /**
     * 1、按事件顺序解析阶段；2、使用有序集合去重；
     * 3、按任务编号返回不可变阶段列表。
     */
    private Map<String, List<String>> collectStages(List<AgentEventEntity> events) {
        Map<String, LinkedHashSet<String>> stagesByTask = new LinkedHashMap<>();
        Map<String, Instant> previousEventTimes = new HashMap<>();
        for (AgentEventEntity event : events) {
            timeConsistencyMonitor.observeEventOrder("agent_event", previousEventTimes.get(event.getTaskId()),
                event.getCreatedAt());
            previousEventTimes.put(event.getTaskId(), event.getCreatedAt());
            AgentTaskEvent taskEvent = readTaskEvent(event);
            if (taskEvent == null || taskEvent.getStage() == null || taskEvent.getStage().isBlank()) {
                continue;
            }
            stagesByTask.computeIfAbsent(event.getTaskId(), ignored -> new LinkedHashSet<>())
                .add(taskEvent.getStage());
        }
        Map<String, List<String>> result = new LinkedHashMap<>();
        stagesByTask.forEach((taskId, stages) -> result.put(taskId, List.copyOf(stages)));
        return result;
    }

    /** 观测任务起止时间，不改变历史接口的耗时计算和负值保护逻辑。 */
    private void observeTaskTimes(List<AgentTaskEntity> tasks, Instant now) {
        tasks.forEach(task -> timeConsistencyMonitor.observeDuration("agent_task",
            task.getStartedAt(), TaskSummaryResponse.resolveEndAt(task, now)));
    }

    /** 按可靠事件顺序收集阶段和工具所属阶段，兼容旧事件缺少阶段的情况。 */
    private TaskTimelineResponse buildTimeline(AgentTaskEntity task, List<AgentEventEntity> events,
        List<ToolExecutionEntity> tools, List<EvidenceEntity> evidence, Instant now) {
        List<String> stageNames = collectStageNames(events);
        Map<String, String> toolStages = collectToolStages(events);
        Map<Long, Integer> evidenceCounts = collectEvidenceCounts(evidence);
        Map<String, List<ToolExecutionResponse>> toolsByStage = new LinkedHashMap<>();
        for (ToolExecutionEntity tool : tools) {
            String stage = toolStages.getOrDefault(tool.getToolCallId(),
                ToolDisplayResolver.displayName(tool.getToolName()));
            if (!stageNames.contains(stage)) {
                stageNames.add(stage);
            }
            int evidenceCount = evidenceCounts.getOrDefault(tool.getId(), 0);
            toolsByStage.computeIfAbsent(stage, ignored -> new ArrayList<>())
                .add(toToolResponse(tool, evidenceCount));
        }
        if (stageNames.isEmpty()) {
            stageNames.add(defaultStage(task));
        }
        List<TaskTimelineStepResponse> steps = buildSteps(task, stageNames, toolsByStage);
        long elapsedMillis = TaskSummaryResponse.resolveElapsedMillis(task, now);
        long thinkingElapsedMillis = collectThinkingElapsedMillis(
            List.of(task), events).getOrDefault(task.getId(), elapsedMillis);
        return new TaskTimelineResponse(task.getId(), task.getStatus(),
            elapsedMillis, thinkingElapsedMillis, steps);
    }

    /** 构建阶段步骤：终态任务不依赖客户端时间，运行中任务只把最后阶段
     * 标记为进行中。 */
    private List<TaskTimelineStepResponse> buildSteps(AgentTaskEntity task, List<String> stageNames,
        Map<String, List<ToolExecutionResponse>> toolsByStage) {
        List<TaskTimelineStepResponse> steps = new ArrayList<>();
        for (int index = 0; index < stageNames.size(); index++) {
            String stage = stageNames.get(index);
            List<ToolExecutionResponse> tools = toolsByStage.getOrDefault(stage, List.of());
            boolean current = "RUNNING".equals(task.getStatus()) && index == stageNames.size() - 1;
            boolean failed = isFailedTask(task) && index == stageNames.size() - 1;
            String status = failed ? "FAILED" : current ? "RUNNING" : "COMPLETED";
            String summary = summarizeStep(tools);
            steps.add(new TaskTimelineStepResponse(stage, stage, status, summary, tools));
        }
        return List.copyOf(steps);
    }

    /** 将阶段中的工具结果压缩为一句话，避免在时间线中重复显示底层工具日志。 */
    private String summarizeStep(List<ToolExecutionResponse> tools) {
        if (tools.isEmpty()) {
            return null;
        }
        if (tools.size() == 1) {
            return tools.get(0).getSummary();
        }
        return "完成 " + tools.size() + " 次查询";
    }

    /** 从工具完成事件读取工具所属展示阶段，工具名称缺失时由查询层提供兜底阶段。 */
    private Map<String, String> collectToolStages(List<AgentEventEntity> events) {
        Map<String, String> result = new HashMap<>();
        for (AgentEventEntity event : events) {
            AgentTaskEvent taskEvent = readTaskEvent(event);
            if (taskEvent == null || taskEvent.getType() != AgentTaskEventType.TOOL_CALL_STARTED
                || taskEvent.getToolCallId() == null || taskEvent.getStage() == null
                || taskEvent.getStage().isBlank()) {
                continue;
            }
            result.putIfAbsent(taskEvent.getToolCallId(), taskEvent.getStage());
        }
        return result;
    }

    /** 按事件顺序去重阶段，保留用户看到的执行顺序。 */
    private List<String> collectStageNames(List<AgentEventEntity> events) {
        LinkedHashSet<String> stages = new LinkedHashSet<>();
        for (AgentEventEntity event : events) {
            AgentTaskEvent taskEvent = readTaskEvent(event);
            if (taskEvent != null && taskEvent.getStage() != null && !taskEvent.getStage().isBlank()) {
                stages.add(taskEvent.getStage());
            }
        }
        return new ArrayList<>(stages);
    }

    /**
     * 1、找到首次进入回答生成阶段的可靠事件；2、计算任务开始到该事件的耗时；
     * 3、没有生成事件时使用任务总耗时，兼容失败和旧任务。
     *
     * 为什么按事件时间计算：客户端时间不可靠，刷新或断线恢复时
     * 必须继续使用服务端口径，避免前端刷新后重新开始计时。
     */
    private Map<String, Long> collectThinkingElapsedMillis(List<AgentTaskEntity> tasks,
        List<AgentEventEntity> events) {
        Map<String, Instant> generationStartedAtByTask = new HashMap<>();
        for (AgentEventEntity event : events) {
            AgentTaskEvent taskEvent = readTaskEvent(event);
            if (taskEvent == null || event.getCreatedAt() == null
                || !isAnswerGenerationStage(taskEvent.getStage())) {
                continue;
            }
            generationStartedAtByTask.merge(event.getTaskId(), event.getCreatedAt(),
                (current, candidate) -> current.isBefore(candidate) ? current : candidate);
        }
        Map<String, Long> result = new HashMap<>();
        Instant now = clock.instant();
        for (AgentTaskEntity task : tasks) {
            long totalElapsedMillis = TaskSummaryResponse.resolveElapsedMillis(task, now);
            Instant generationStartedAt = generationStartedAtByTask.get(task.getId());
            if (task.getStartedAt() == null || generationStartedAt == null) {
                result.put(task.getId(), totalElapsedMillis);
                continue;
            }
            long thinkingElapsedMillis = Math.max(0,
                java.time.Duration.between(task.getStartedAt(), generationStartedAt).toMillis());
            result.put(task.getId(), Math.min(totalElapsedMillis, thinkingElapsedMillis));
        }
        return result;
    }

    /** 判断用户看到的生成阶段，涵盖回答和排查结论两种文案。 */
    private boolean isAnswerGenerationStage(String stage) {
        return stage != null && stage.startsWith("正在生成");
    }

    /** 统计每个工具执行产生的证据数量，只返回数量不返回原始证据内容。 */
    private Map<Long, Integer> collectEvidenceCounts(List<EvidenceEntity> evidence) {
        Map<Long, Integer> counts = new HashMap<>();
        for (EvidenceEntity item : evidence) {
            if (item.getToolExecutionId() != null) {
                counts.merge(item.getToolExecutionId(), 1, Integer::sum);
            }
        }
        return counts;
    }

    /** 把数据库工具生命周期转换成对外安全工具摘要。 */
    private ToolExecutionResponse toToolResponse(ToolExecutionEntity tool, int evidenceCount) {
        String status = ToolDisplayResolver.status(tool.getStatus());
        return ToolExecutionResponse.builder().toolCallId(tool.getToolCallId()).toolName(null)
            .displayName(ToolDisplayResolver.displayName(tool.getToolName())).status(status)
            .summary(ToolDisplayResolver.summary(tool.getStatus(), evidenceCount))
            .durationMillis(tool.getDurationMs()).evidenceCount(evidenceCount)
            .success("SUCCEEDED".equals(tool.getStatus())).build();
    }

    /** 任务异常终止时将最后一个展示阶段标为失败，其他已完成阶段保持成功。 */
    private boolean isFailedTask(AgentTaskEntity task) {
        return "FAILED".equals(task.getStatus()) || "INTERRUPTED".equals(task.getStatus());
    }

    /** 没有过程事件时提供不误导用户的兜底阶段，兼容早期历史任务。 */
    private String defaultStage(AgentTaskEntity task) {
        if ("RUNNING".equals(task.getStatus())) {
            return "任务执行中";
        }
        if (isFailedTask(task)) {
            return "任务执行失败";
        }
        return "任务已完成";
    }

    /** 解析可靠事件载荷；单条历史事件损坏时跳过该事件，不影响其他任务摘要。 */
    private AgentTaskEvent readTaskEvent(AgentEventEntity event) {
        if (event.getEventData() == null || event.getEventData().isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(event.getEventData(), AgentTaskEvent.class);
        } catch (JacksonException exception) {
            log.warn("任务阶段事件解析失败，跳过该事件，taskId={}，eventId={}",
                event.getTaskId(), event.getId(), exception);
            return null;
        }
    }
}
