package com.aiagent.agent.web.controller;

import com.aiagent.agent.common.user.CurrentUserService;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.observability.TaskFirstTokenMetrics;
import com.aiagent.agent.task.api.CreateTaskRequest;
import com.aiagent.agent.task.api.SubmitTaskResponse;
import com.aiagent.agent.task.api.TaskTimelineResponse;
import com.aiagent.agent.task.api.TaskStatusResponse;
import com.aiagent.agent.task.event.AgentTaskEvent;
import com.aiagent.agent.task.event.AgentTaskEventType;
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
import reactor.core.Disposable;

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
    private final TaskFirstTokenMetrics taskFirstTokenMetrics;

    /** 1、幂等创建并启动任务；2、返回任务标识；3、由独立事件接口提供流式输出。 */
    @PostMapping(value = "/conversations/{conversationId}/tasks/submit", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public SubmitTaskResponse submitTask(
        @RequestHeader(name = "X-Tenant-Id", required = false) String tenantId,
        @RequestHeader(name = "X-User-Id", required = false) String userId,
        @RequestHeader(name = "Idempotency-Key") String idempotencyKey,
        @PathVariable String conversationId,
        @Valid @RequestBody CreateTaskRequest request) {
        UserRequestContext userContext = currentUserService.getCurrentUser(tenantId, userId);
        return new SubmitTaskResponse(taskLifecycleService.submitTask(userContext, conversationId, request, idempotencyKey));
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
        Disposable subscription = taskLifecycleService.resumeTaskEvents(userContext, taskId, lastEventId,
            event -> sendEvent(emitter, event), exception -> completeWithError(emitter, exception));
        emitter.onCompletion(subscription::dispose);
        emitter.onTimeout(subscription::dispose);
        emitter.onError(ignored -> subscription.dispose());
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

    /** 从数据库主表读取任务状态，供断线页面轻量核对终态。 */
    @GetMapping("/tasks/{taskId}/status")
    public TaskStatusResponse getTaskStatus(
        @RequestHeader(name = "X-Tenant-Id", required = false) String tenantId,
        @RequestHeader(name = "X-User-Id", required = false) String userId,
        @PathVariable String taskId) {
        return taskLifecycleService.getTaskStatus(currentUserService.getCurrentUser(tenantId, userId), taskId);
    }

    /** 在 MySQL 记录取消请求，执行实例按数据库状态在安全边界停止。 */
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

    /** 1、写入事件和结构化数据；2、成功后记录 TTFT；3、终态送达后清理测量并关闭连接。 */
    private void sendEvent(SseEmitter emitter, TaskStreamEvent streamEvent) {
        AgentTaskEvent event = streamEvent.event();
        try {
            synchronized (emitter) {
                emitter.send(SseEmitter.event().id(streamEvent.id())
                    .name(event.getType().getEventName()).data(event));
                // 只有响应层确认写入成功后才结束 TTFT。
                // 模型侧产生文本不等于用户已收到。
                taskFirstTokenMetrics.recordSentEvent(event);
                if (isTaskFinished(event)) {
                    // 只有终态真正送达后才确认无回答，不能在异步发布之前提前清理测量。
                    taskFirstTokenMetrics.finishTask(event.getTaskId(), event);
                    emitter.complete();
                }
            }
        } catch (IOException exception) {
            emitter.completeWithError(exception);
            throw new IllegalStateException("SSE 连接已经关闭", exception);
        }
    }

    /** 事件读取失败时结束当前 SSE 请求，并把异常交给统一异常处理器。 */
    private void completeWithError(SseEmitter emitter, Throwable exception) {
        emitter.completeWithError(exception);
    }

    /** 判断终态事件，避免客户端在任务结束后继续等待连接。 */
    private boolean isTaskFinished(AgentTaskEvent event) {
        return event.getType() == AgentTaskEventType.TASK_COMPLETED
            || event.getType() == AgentTaskEventType.TASK_FAILED;
    }
}
