package com.aiagent.agent.web.controller;

import com.aiagent.agent.common.user.CurrentUserService;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.core.AgentLoopService;
import com.aiagent.agent.task.api.CreateTaskRequest;
import com.aiagent.agent.task.api.TaskTimelineResponse;
import com.aiagent.agent.task.event.AgentTaskEvent;
import com.aiagent.agent.task.event.TaskStreamEvent;
import com.aiagent.agent.task.service.AgentTaskQueryService;
import com.aiagent.agent.task.service.AgentTaskRunner;
import com.aiagent.agent.task.service.TaskLifecycleService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 创建、继续读取和取消后台排障任务。
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1")
public class AgentTaskController {

    private final CurrentUserService currentUserService;
    private final TaskLifecycleService taskLifecycleService;
    private final AgentTaskQueryService agentTaskQueryService;

    /**
     * HTTP 入口：创建排障任务并返回事件流。
     *
     * <p>核心执行导航：本方法 -> {@link TaskLifecycleService#startTask} ->
     * {@link AgentTaskRunner#runTask} -> {@link AgentLoopService} 的 executeLoop。</p>
     * <p>1、校验当前用户和重复请求标识；2、启动任务；3、返回带事件 ID 的 SSE。</p>
     */
    @PostMapping(value = "/conversations/{conversationId}/tasks",
        produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<AgentTaskEvent>> startTask(
        @RequestHeader(name = "X-Tenant-Id", required = false) String tenantId,
        @RequestHeader(name = "X-User-Id", required = false) String userId,
        @RequestHeader(name = "Idempotency-Key") String idempotencyKey,
        @PathVariable String conversationId,
        @Valid @RequestBody CreateTaskRequest request) {
        UserRequestContext userContext = currentUserService.getCurrentUser(tenantId, userId);
        return taskLifecycleService.startTask(userContext, conversationId, request, idempotencyKey)
            .map(this::toSse);
    }

    /** 1、验证任务属于当前用户；2、从 Last-Event-ID 后继续发送事件。 */
    @GetMapping(value = "/tasks/{taskId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<AgentTaskEvent>> resumeTaskEvents(
        @RequestHeader(name = "X-Tenant-Id", required = false) String tenantId,
        @RequestHeader(name = "X-User-Id", required = false) String userId,
        @RequestHeader(name = "Last-Event-ID", required = false) String lastEventId,
        @PathVariable String taskId) {
        UserRequestContext userContext = currentUserService.getCurrentUser(tenantId, userId);
        return taskLifecycleService.resumeTaskEvents(userContext, taskId, lastEventId).map(this::toSse);
    }

    /** 1、校验任务所有权；2、按需读取阶段和工具摘要；3、隐藏原始参数与工具结果。 */
    @GetMapping("/tasks/{taskId}/timeline")
    public Mono<TaskTimelineResponse> getTaskTimeline(
        @RequestHeader(name = "X-Tenant-Id", required = false) String tenantId,
        @RequestHeader(name = "X-User-Id", required = false) String userId,
        @PathVariable String taskId) {
        UserRequestContext userContext = currentUserService.getCurrentUser(tenantId, userId);
        return agentTaskQueryService.getOwnedTaskTimeline(userContext, taskId);
    }

    /** 1、在 MySQL 记录取消请求；2、通过 Redis 通知实际执行实例。 */
    @PostMapping("/tasks/{taskId}/cancel")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Mono<Void> cancelTask(
        @RequestHeader(name = "X-Tenant-Id", required = false) String tenantId,
        @RequestHeader(name = "X-User-Id", required = false) String userId,
        @PathVariable String taskId) {
        return taskLifecycleService.cancelTask(currentUserService.getCurrentUser(tenantId, userId), taskId);
    }

    /** 1、写入事件名称和 Redis Stream ID；2、附加结构化数据。 */
    private ServerSentEvent<AgentTaskEvent> toSse(TaskStreamEvent streamEvent) {
        AgentTaskEvent event = streamEvent.event();
        return ServerSentEvent.builder(event).id(streamEvent.id())
            .event(event.getType().getEventName()).build();
    }
}
