package com.aiagent.agent.task.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.task.AgentExecutionScheduler;
import com.aiagent.agent.conversation.enums.ConversationMode;
import com.aiagent.agent.conversation.service.ConversationQueryService;
import com.aiagent.agent.conversation.service.ConversationTitleService;
import com.aiagent.agent.observability.TaskFirstTokenMetrics;
import com.aiagent.agent.task.api.CreateTaskRequest;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.enums.TaskStatus;
import com.aiagent.agent.task.event.AgentTaskEvent;
import com.aiagent.agent.task.event.TaskEventService;
import com.aiagent.agent.task.event.TaskEventDeliveryScheduler;
import com.aiagent.agent.task.event.TaskStreamEvent;
import com.aiagent.agent.task.model.TaskStartResult;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.Disposable;
import reactor.core.scheduler.Schedulers;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** 验证后台任务提交幂等，以及运行中任务始终从可靠事件流按游标恢复。 */
class TaskConnectionRecoveryTests {

    private final AgentTaskQueryService taskQueryService = mock(AgentTaskQueryService.class);
    private final AgentTaskPersistenceService taskPersistenceService = mock(AgentTaskPersistenceService.class);
    private final TaskEventService taskEventService = mock(TaskEventService.class);
    private final TaskEventDeliveryScheduler deliveryScheduler = mock(TaskEventDeliveryScheduler.class);
    private final AgentExecutionScheduler executionScheduler = mock(AgentExecutionScheduler.class);
    private final TaskExecutionRegistry executionRegistry = mock(TaskExecutionRegistry.class);
    private final TaskFirstTokenMetrics firstTokenMetrics = mock(TaskFirstTokenMetrics.class);
    private final ConversationTitleService conversationTitleService = mock(ConversationTitleService.class);
    private TaskLifecycleService lifecycleService;

    @BeforeEach
    void setUp() {
        when(deliveryScheduler.scheduler()).thenReturn(Schedulers.immediate());
        lifecycleService = new TaskLifecycleService(mock(ConversationQueryService.class), taskQueryService,
            taskPersistenceService, taskEventService, deliveryScheduler,
            mock(AgentTaskRunner.class), executionScheduler, executionRegistry, firstTokenMetrics,
            conversationTitleService);
    }

    @Test
    void shouldReturnExistingTaskWithoutStartingAnotherExecution() {
        UserRequestContext user = new UserRequestContext("tenant", "user");
        AgentTaskEntity task = new AgentTaskEntity();
        task.setId("task-1");
        CreateTaskRequest request = mock(CreateTaskRequest.class);
        when(taskPersistenceService.createTask(user, "conversation-1", request, "same-key"))
            .thenReturn(TaskStartResult.existing(task));

        String taskId = lifecycleService.submitTask(user, "conversation-1", request, "same-key");

        assertThat(taskId).isEqualTo("task-1");
        verifyNoInteractions(executionScheduler, conversationTitleService);
    }

    @Test
    void shouldReturnTaskIdAfterPersistingAndSubmittingExecution() {
        UserRequestContext user = new UserRequestContext("tenant", "user");
        CreateTaskRequest request = mock(CreateTaskRequest.class);
        AgentTaskEntity task = new AgentTaskEntity();
        task.setId("task-2");
        task.setConversationId("conversation-1");
        when(request.content()).thenReturn("排查订单超时");
        TaskStartResult startResult = TaskStartResult.created(
            task, ConversationMode.PROBLEM, null, null, null, true);
        when(taskPersistenceService.createTask(user, "conversation-1", request, "new-key"))
            .thenReturn(startResult);
        when(executionScheduler.submit(any(Runnable.class), any())).thenReturn(CompletableFuture.completedFuture(null));

        String taskId = lifecycleService.submitTask(user, "conversation-1", request, "new-key");

        assertThat(taskId).isEqualTo("task-2");
        verify(taskPersistenceService).createTask(user, "conversation-1", request, "new-key");
        verify(conversationTitleService).startTitleGeneration(user, startResult, "排查订单超时");
        verify(executionScheduler).submit(any(Runnable.class), any());
    }

    @Test
    void shouldNotExecuteAgainWhenConcurrentRetryFindsTaskInsideTransaction() {
        UserRequestContext user = new UserRequestContext("tenant", "user");
        CreateTaskRequest request = mock(CreateTaskRequest.class);
        AgentTaskEntity task = new AgentTaskEntity();
        task.setId("task-existing");
        when(taskPersistenceService.createTask(user, "conversation-1", request, "same-key"))
            .thenReturn(TaskStartResult.existing(task));

        String taskId = lifecycleService.submitTask(user, "conversation-1", request, "same-key");

        assertThat(taskId).isEqualTo("task-existing");
        verifyNoInteractions(executionScheduler, firstTokenMetrics);
    }

    @Test
    void shouldPersistFailureWhenExecutionPoolRejectsSubmittedTask() {
        UserRequestContext user = new UserRequestContext("tenant", "user");
        CreateTaskRequest request = mock(CreateTaskRequest.class);
        AgentTaskEntity task = new AgentTaskEntity();
        task.setId("task-rejected");
        task.setConversationId("conversation-1");
        when(taskPersistenceService.createTask(user, "conversation-1", request, "request-key"))
            .thenReturn(TaskStartResult.created(task, ConversationMode.PROBLEM, null, null, null));
        when(executionScheduler.submit(any(Runnable.class), any()))
            .thenThrow(new RejectedExecutionException("线程池已满"));

        String taskId = lifecycleService.submitTask(user, "conversation-1", request, "request-key");

        assertThat(taskId).isEqualTo("task-rejected");
        verify(taskPersistenceService).finishTask(any(), any());
        verify(taskEventService).appendTerminalEvent(eq("task-rejected"), any());
    }

    @Test
    void shouldReadLightweightTaskStatusFromOwnedTask() {
        UserRequestContext user = new UserRequestContext("tenant", "user");
        AgentTaskEntity task = new AgentTaskEntity();
        task.setId("task-status");
        task.setStatus(TaskStatus.COMPLETED.name());
        when(taskQueryService.getOwnedTask(user, "task-status")).thenReturn(task);

        var response = lifecycleService.getTaskStatus(user, "task-status");

        assertThat(response.getTaskId()).isEqualTo("task-status");
        assertThat(response.getStatus()).isEqualTo("COMPLETED");
        verify(taskQueryService).getOwnedTask(user, "task-status");
    }

    @Test
    void shouldReplayRedisEventsFromGivenCursor() {
        UserRequestContext user = new UserRequestContext("tenant", "user");
        AgentTaskEntity task = new AgentTaskEntity();
        task.setId("task-3");
        task.setTenantId("tenant");
        task.setUserId("user");
        task.setStatus(TaskStatus.RUNNING.name());
        TaskStreamEvent event = new TaskStreamEvent("12-0", AgentTaskEvent.contentDelta("task-3", "继续"));
        when(taskQueryService.getOwnedTask(user, "task-3")).thenReturn(task);
        when(taskQueryService.getOwnedTaskReactive(user, "task-3")).thenReturn(Mono.just(task));
        when(taskEventService.resumeEventsReactive("task-3", "11-0")).thenReturn(Flux.fromIterable(List.of(event)));
        @SuppressWarnings("unchecked")
        Consumer<TaskStreamEvent> listener = mock(Consumer.class);

        Disposable subscription = lifecycleService.resumeTaskEvents(user, "task-3", "11-0",
            listener, ignored -> { });

        verify(taskEventService).resumeEventsReactive("task-3", "11-0");
        verify(listener).accept(event);
        subscription.dispose();
    }

    @Test
    void shouldSendDatabaseResultWhenRedisHasNoTerminalEvent() throws InterruptedException {
        UserRequestContext user = new UserRequestContext("tenant", "user");
        AgentTaskEntity running = new AgentTaskEntity();
        running.setId("task-4");
        running.setTenantId("tenant");
        running.setUserId("user");
        running.setStatus(TaskStatus.RUNNING.name());
        AgentTaskEntity completed = new AgentTaskEntity();
        completed.setId("task-4");
        completed.setConversationId("conversation-1");
        completed.setTenantId("tenant");
        completed.setUserId("user");
        completed.setStatus(TaskStatus.COMPLETED.name());
        when(taskQueryService.getOwnedTask(user, "task-4")).thenReturn(running);
        when(taskQueryService.getOwnedTaskReactive(user, "task-4")).thenReturn(Mono.just(completed));
        when(taskEventService.resumeEventsReactive("task-4", "0-0")).thenReturn(Flux.never());
        ConversationQueryService queryService = mock(ConversationQueryService.class);
        when(queryService.findMessageReactive("conversation-1", null)).thenReturn(Mono.just(Optional.empty()));
        TaskLifecycleService service = new TaskLifecycleService(queryService, taskQueryService,
            taskPersistenceService, taskEventService, deliveryScheduler,
            mock(AgentTaskRunner.class), executionScheduler,
            executionRegistry, firstTokenMetrics, conversationTitleService);
        CountDownLatch received = new CountDownLatch(1);
        Disposable subscription = service.resumeTaskEvents(user, "task-4", null,
            event -> {
                if (event.event().getType().name().equals("TASK_COMPLETED")) {
                    received.countDown();
                }
            }, ignored -> { });

        assertThat(received.await(2, TimeUnit.SECONDS)).isTrue();
        subscription.dispose();
    }
}
