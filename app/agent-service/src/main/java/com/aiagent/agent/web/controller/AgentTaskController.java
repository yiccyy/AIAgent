package com.aiagent.agent.web.controller;

import com.aiagent.agent.common.user.CurrentUserService;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.task.api.CreateTaskRequest;
import com.aiagent.agent.task.api.TaskTimelineResponse;
import com.aiagent.agent.task.event.AgentTaskEvent;
import com.aiagent.agent.task.event.AgentTaskEventType;
import com.aiagent.agent.task.event.TaskEventLivePublisher.TaskEventSubscription;
import com.aiagent.agent.task.event.TaskStreamEvent;
import com.aiagent.agent.task.service.TaskLifecycleService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;

/**
 * 创建、继续读取和取消排障任务。
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1")
public class AgentTaskController {

    private final CurrentUserService currentUserService;
    private final TaskLifecycleService taskLifecycleService;

    /**
     * HTTP 入口：创建排障任务并返回事件流。
     *
     * <p>核心执行导航：本方法 -> {@link TaskLifecycleService#startTask} ->
     * {@code AgentTaskRunner.runTask} -> {@code AgentLoopService.runMainLoop}。</p>
     * <p>1、校验当前用户和重复请求标识；2、启动任务；3、返回带事件 ID 的 SSE。</p>
     */
    @PostMapping(value = "/conversations/{conversationId}/tasks",
        produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter startTask(
        @RequestHeader(name = "X-Tenant-Id", required = false) String tenantId,
        @RequestHeader(name = "X-User-Id", required = false) String userId,
        @RequestHeader(name = "Idempotency-Key") String idempotencyKey,
        @PathVariable String conversationId,
        @Valid @RequestBody CreateTaskRequest request) {
        UserRequestContext userContext = currentUserService.getCurrentUser(tenantId, userId);
        SseEmitter emitter = createEmitter();
        TaskEventSubscription subscription = taskLifecycleService.startTask(userContext, conversationId, request, idempotencyKey,
            event -> sendEvent(emitter, event), exception -> completeWithError(emitter, exception));
        if (subscription != null) {
            emitter.onCompletion(subscription::close);
        }
        return emitter;
    }

    /** 1、验证任务属于当前用户；2、从 Last-Event-ID 后继续发送事件。 */
    @GetMapping(value = "/tasks/{taskId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter resumeTaskEvents(
        @RequestHeader(name = "X-Tenant-Id", required = false) String tenantId,
        @RequestHeader(name = "X-User-Id", required = false) String userId,
        @RequestHeader(name = "Last-Event-ID", required = false) String lastEventId,
        @PathVariable String taskId) {
        UserRequestContext userContext = currentUserService.getCurrentUser(tenantId, userId);
        SseEmitter emitter = createEmitter();
        taskLifecycleService.resumeTaskEvents(userContext, taskId, lastEventId,
            event -> sendEvent(emitter, event), exception -> completeWithError(emitter, exception));
        return emitter;
    }

    /** 1、校验任务所有权；2、按需读取阶段和工具摘要；3、隐藏原始参数与工具结果。 */
    @GetMapping("/tasks/{taskId}/timeline")
    public TaskTimelineResponse getTaskTimeline(
        @RequestHeader(name = "X-Tenant-Id", required = false) String tenantId,
        @RequestHeader(name = "X-User-Id", required = false) String userId,
        @PathVariable String taskId) {
        UserRequestContext userContext = currentUserService.getCurrentUser(tenantId, userId);
        return taskLifecycleService.getTaskTimeline(userContext, taskId);
    }

    /** 1、在 MySQL 记录取消请求；2、通过 Redis 通知实际执行实例。 */
    @PostMapping("/tasks/{taskId}/cancel")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void cancelTask(
        @RequestHeader(name = "X-Tenant-Id", required = false) String tenantId,
        @RequestHeader(name = "X-User-Id", required = false) String userId,
        @PathVariable String taskId) {
        taskLifecycleService.cancelTask(currentUserService.getCurrentUser(tenantId, userId), taskId);
    }

    /** 创建任务事件响应对象；客户端断开只关闭连接，不取消任务执行线程。 */
    private SseEmitter createEmitter() {
        SseEmitter emitter = new SseEmitter();
        emitter.onTimeout(emitter::complete);
        emitter.onError(ignored -> emitter.complete());
        return emitter;
    }

    /** 1、写入事件名称和 Redis Stream ID；2、附加结构化数据；3、终态后关闭连接。 */
    private void sendEvent(SseEmitter emitter, TaskStreamEvent streamEvent) {
        AgentTaskEvent event = streamEvent.event();
        try {
            synchronized (emitter) {
                emitter.send(SseEmitter.event().id(streamEvent.id())
                    .name(event.getType().getEventName()).data(event));
                if (isTaskFinished(event)) {
                    emitter.complete();
                }
            }
        } catch (IOException exception) {
            emitter.completeWithError(exception);
            throw new IllegalStateException("SSE 连接已经关闭", exception);
        }
    }

    /** 事件读取或任务启动失败时结束当前 SSE 请求，并把异常交给统一异常处理器。 */
    private void completeWithError(SseEmitter emitter, Throwable exception) {
        emitter.completeWithError(exception);
    }

    /** 判断终态事件，避免客户端在任务结束后继续等待连接。 */
    private boolean isTaskFinished(AgentTaskEvent event) {
        return event.getType() == AgentTaskEventType.TASK_COMPLETED
            || event.getType() == AgentTaskEventType.TASK_FAILED;
    }
}
