package com.aiagent.agent.conversation.service;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.conversation.api.ConversationResponse;
import com.aiagent.agent.conversation.api.CreateConversationRequest;
import com.aiagent.agent.conversation.api.MessageResponse;
import com.aiagent.agent.conversation.api.UpdateConversationRequest;
import com.aiagent.agent.conversation.cache.ConversationCacheMessage;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.task.api.CreateTaskRequest;
import com.aiagent.agent.task.entity.ToolExecutionEntity;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.enums.TaskOutcome;
import com.aiagent.agent.task.enums.TaskStatus;
import com.aiagent.agent.task.event.AgentTaskEvent;
import com.aiagent.agent.task.event.AgentTaskEventType;
import com.aiagent.agent.task.event.TaskEventService;
import com.aiagent.agent.task.model.TaskResult;
import com.aiagent.agent.task.model.TaskStartResult;
import com.aiagent.agent.task.service.AgentTaskPersistenceService;
import com.aiagent.agent.task.service.AgentTaskQueryService;
import com.aiagent.agent.task.service.ToolExecutionLifecycleService;
import com.aiagent.agent.tool.constant.ToolResultDescriptionConstants;
import com.aiagent.agent.tool.api.ToolInvocationTarget;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.PreparedToolExecution;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.model.ToolResultStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import reactor.test.StepVerifier;

/**
 * 使用真实 MySQL 和 Redis 验证事务、防重复请求、会话缓存及跨实例协调。
 */
@SpringBootTest(properties = {
    "app.llm.api-key=test-key",
    "app.task.heartbeat-timeout=5s",
    "app.task.heartbeat-interval=1s",
    "app.conversation.recent-message-rounds=1"
})
@Testcontainers(disabledWithoutDocker = true)
class ConversationPersistenceIntegrationTests {

    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.0")
        .withDatabaseName("aiagent").withUsername("aiagent").withPassword("aiagent")
        // 测试环境直接加载数据库平台维护的完整 DDL，生产环境不由应用自动执行。
        .withInitScript("db/agent-service-schema.sql");

    @Container
    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:latest")
        .withExposedPorts(6379);

    @Autowired
    private ConversationManagementService conversationManagementService;

    @Autowired
    private AgentTaskPersistenceService taskPersistenceService;

    @Autowired
    private ToolExecutionLifecycleService toolExecutionLifecycleService;

    @Autowired
    private ConversationQueryService queryService;

    @Autowired
    private AgentTaskQueryService taskQueryService;

    @Autowired
    private ConversationCacheService cacheService;

    @Autowired
    private TaskEventService eventStreamService;

    @Autowired
    private ConversationMapper conversationMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** 1、把 Spring 数据源指向 MySQL 容器；2、把会话缓存指向 Redis 容器。 */
    @DynamicPropertySource
    static void registerInfrastructure(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", REDIS::getFirstMappedPort);
    }

    @Test
    void shouldPersistTaskAndToolResultAndEnforcePreviousMessageAndIdempotency() {
        // 1、创建并完成首轮；2、验证工具记录；3、验证防重复请求；
        // 4、拒绝错误的上一条助手消息。
        UserRequestContext userContext = new UserRequestContext("tenant-a", "user-a");
        ConversationResponse conversation = conversationManagementService.createConversationReactive(userContext,
            new CreateConversationRequest(null)).block();
        TaskStartResult taskStartResult = taskPersistenceService.createTaskReactive(userContext, conversation.id(),
            new CreateTaskRequest("检查订单服务", null), "idem-1").block();
        // 首轮事务必须立即写入兜底标题，避免模型较慢时界面长期显示“新对话”。
        assertThat(taskStartResult.titleGenerationNeeded()).isTrue();
        assertThat(conversationMapper.findConversation(conversation.id(), "tenant-a", "user-a"))
            .satisfies(saved -> {
                assertThat(saved.getTitle()).isEqualTo("检查订单服务");
                assertThat(saved.getTitleSource()).isEqualTo("FALLBACK");
            });
        ToolExecutionResult tool = ToolExecutionResult.success("call-1", "service_status",
            ToolResultStatus.SUCCESS, ToolResultDescriptionConstants.SUCCESS,
            new tools.jackson.databind.ObjectMapper().createObjectNode().put("status", "UP"), 1)
            .withCallDetails("{\"service\":\"order\"}", 35);
        ToolCall toolCall = new ToolCall(
            "call-1", "function", "service_status", "{\"service\":\"order\"}");
        PreparedToolExecution preparedExecution = PreparedToolExecution.executable(toolCall,
            org.mockito.Mockito.mock(ToolInvocationTarget.class), toolCall.arguments(), "schema-hash");
        toolExecutionLifecycleService.createPendingExecutionsReactive(taskStartResult.task().getId(),
            List.of(preparedExecution)).block();
        toolExecutionLifecycleService.markRunningReactive(taskStartResult.task().getId(), toolCall.id()).block();
        toolExecutionLifecycleService.completeExecutionReactive(taskStartResult.task().getId(), tool).block();
        taskPersistenceService.finishTaskReactive(taskStartResult, new TaskResult(TaskStatus.COMPLETED.name(),
            "订单服务正常", 2, null, null, TaskOutcome.CONTINUE.name(), null, null, List.of(tool),
            false))
            .block();

        assertThat(conversationMapper.listToolExecutions(taskStartResult.task().getId()))
            .singleElement().satisfies(execution -> {
                assertThat(execution.getArgumentsJson()).contains("order");
                assertThat(execution.getResultSentToModel()).contains("UP");
                assertThat(execution.getDurationMs()).isEqualTo(35);
                assertThat(execution.getStatus()).isEqualTo("SUCCEEDED");
            });
        TaskStartResult duplicate = taskPersistenceService.createTaskReactive(userContext, conversation.id(),
            new CreateTaskRequest("检查订单服务", null), "idem-1").block();
        assertThat(duplicate.existingTask()).isTrue();
        assertThatThrownBy(() -> taskPersistenceService.createTaskReactive(userContext, conversation.id(),
            new CreateTaskRequest("检查其他服务", null), "idem-1").block())
            .isInstanceOf(AgentException.class)
            .hasMessageContaining("Idempotency-Key 已用于其他任务请求");
        assertThatThrownBy(() -> taskPersistenceService.createTaskReactive(userContext, conversation.id(),
            new CreateTaskRequest("继续检查", 999L), "idem-2").block())
            .isInstanceOf(AgentException.class);
    }

    @Test
    void shouldNeverOverwriteUserTitleWithLateModelResult() {
        // 1、首轮写入兜底标题；2、用户手工改名；3、迟到的模型结果不得覆盖。
        UserRequestContext user = new UserRequestContext("tenant-title", "user-title");
        ConversationResponse conversation = conversationManagementService.createConversationReactive(user,
            new CreateConversationRequest(null)).block();
        taskPersistenceService.createTaskReactive(user, conversation.id(),
            new CreateTaskRequest("排查支付回调超时", null), "idem-title").block();
        conversationManagementService.updateConversationReactive(user, conversation.id(),
            new UpdateConversationRequest("支付告警复盘", null)).block();

        Boolean changed = conversationManagementService.updateGeneratedTitleReactive(
            user, conversation.id(), "支付回调超时").block();

        assertThat(changed).isFalse();
        assertThat(conversationMapper.findConversation(conversation.id(), "tenant-title", "user-title"))
            .satisfies(saved -> {
                assertThat(saved.getTitle()).isEqualTo("支付告警复盘");
                assertThat(saved.getTitleSource()).isEqualTo("USER");
            });
    }

    @Test
    void shouldPublishTerminalEventAfterTaskStatusIsCommitted() {
        // 1、创建并完成任务；2、在任务终态追加完成事件；
        // 3、验证事件可续传且续传会自动结束。
        UserRequestContext userContext = new UserRequestContext("tenant-terminal", "user-terminal");
        ConversationResponse conversation = conversationManagementService.createConversationReactive(userContext,
            new CreateConversationRequest(null)).block();
        TaskStartResult task = taskPersistenceService.createTaskReactive(userContext, conversation.id(),
            new CreateTaskRequest("验证终态事件", null), "idem-terminal").block();

        taskPersistenceService.finishTaskReactive(task, new TaskResult(TaskStatus.COMPLETED.name(),
            "任务已经完成", 1, null, null, TaskOutcome.CONTINUE.name(), null, null, List.of(),
            false))
            .block();

        AgentTaskEvent completedEvent = AgentTaskEvent.taskCompleted(task.task().getId(), "任务已经完成", 1,
            List.of(), 20L, TaskOutcome.CONTINUE, null);
        eventStreamService.appendTerminalEvent(task.task().getId(), completedEvent);
        StepVerifier.create(eventStreamService.resumeEventsReactive(task.task().getId(), "0-0")
            .takeUntil(event -> event.event().getType() == AgentTaskEventType.TASK_COMPLETED))
            .expectNextMatches(event -> event.event().getType() == AgentTaskEventType.TASK_COMPLETED)
            .verifyComplete();
    }

    @Test
    void shouldWakeWaitingEventReaderAndContinueFromCursor() {
        // 1、先订阅尚无事件的任务；2、写入后立即唤醒读取；
        // 3、断开后从事件 ID 继续且不重复。
        UserRequestContext user = new UserRequestContext("tenant-live-event", "user-live-event");
        ConversationResponse conversation = conversationManagementService.createConversationReactive(user,
            new CreateConversationRequest(null)).block();
        TaskStartResult task = taskPersistenceService.createTaskReactive(user, conversation.id(),
            new CreateTaskRequest("验证实时事件", null), "idem-live-event").block();
        String taskId = task.task().getId();
        AtomicReference<String> cursor = new AtomicReference<>();

        StepVerifier.create(eventStreamService.resumeEventsReactive(taskId, "0-0").take(1))
            .then(() -> eventStreamService.appendEvent(taskId, null, 0,
                AgentTaskEvent.contentDelta(taskId, "第一段")))
            .assertNext(event -> {
                cursor.set(event.id());
                assertThat(event.event().getContent()).isEqualTo("第一段");
            })
            .expectComplete()
            .verify(Duration.ofSeconds(10));
        StepVerifier.create(eventStreamService.resumeEventsReactive(taskId, cursor.get()).take(1))
            .then(() -> eventStreamService.appendEvent(taskId, null, 0,
                AgentTaskEvent.contentDelta(taskId, "第二段")))
            .assertNext(event -> assertThat(event.event().getContent()).isEqualTo("第二段"))
            .expectComplete()
            .verify(Duration.ofSeconds(10));
    }

    @Test
    void shouldKeepTaskEventsInDatabaseWhenRedisStopsAndPublishInOrderAfterRecovery() {
        UserRequestContext user = new UserRequestContext("tenant-event-recovery", "user-event-recovery");
        ConversationResponse conversation = conversationManagementService.createConversationReactive(user,
            new CreateConversationRequest(null)).block();
        TaskStartResult task = taskPersistenceService.createTaskReactive(user, conversation.id(),
            new CreateTaskRequest("验证事件补发", null), "idem-event-recovery").block();
        String taskId = task.task().getId();
        REDIS.getDockerClient().pauseContainerCmd(REDIS.getContainerId()).exec();
        try {
            // 1、Redis 不可用时继续保存事件；2、数据库保持原始顺序；3、恢复后自动有序补发。
            eventStreamService.appendEvent(taskId, null, 0, AgentTaskEvent.contentDelta(taskId, "第一段"));
            eventStreamService.appendEvent(taskId, null, 0, AgentTaskEvent.contentDelta(taskId, "第二段"));
            Integer savedCount = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM agent_event WHERE task_id = ? AND event_type = 'TASK_EVENT'
                """, Integer.class, taskId);
            assertThat(savedCount).isEqualTo(2);
        } finally {
            REDIS.getDockerClient().unpauseContainerCmd(REDIS.getContainerId()).exec();
        }
        StepVerifier.create(eventStreamService.resumeEventsReactive(taskId, "0-0").take(2))
            .expectNextMatches(event -> event.event().getEventSequence() == 1
                && "第一段".equals(event.event().getContent()))
            .expectNextMatches(event -> event.event().getEventSequence() == 2
                && "第二段".equals(event.event().getContent()))
            .expectComplete()
            .verify(Duration.ofSeconds(20));
    }

    @Test
    void shouldCreateOnlyOneTaskForConcurrentSameKeyRequests() throws Exception {
        UserRequestContext user = new UserRequestContext("tenant-same-key", "user-same-key");
        ConversationResponse conversation = conversationManagementService.createConversationReactive(user,
            new CreateConversationRequest(null)).block();
        CreateTaskRequest request = new CreateTaskRequest("并发提交同一问题", null);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> createAfterSignal(user, conversation.id(), request, ready, start));
            var second = executor.submit(() -> createAfterSignal(user, conversation.id(), request, ready, start));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            TaskStartResult firstResult = first.get(10, TimeUnit.SECONDS);
            TaskStartResult secondResult = second.get(10, TimeUnit.SECONDS);
            assertThat(firstResult.task().getId()).isEqualTo(secondResult.task().getId());
            assertThat(firstResult.existingTask() || secondResult.existingTask()).isTrue();
        } finally {
            executor.shutdownNow();
        }
    }

    /** 让两次请求同时进入事务，验证会话行锁覆盖真实竞争场景。 */
    private TaskStartResult createAfterSignal(UserRequestContext user, String conversationId,
        CreateTaskRequest request, CountDownLatch ready, CountDownLatch start) throws InterruptedException {
        ready.countDown();
        start.await();
        return taskPersistenceService.createTask(user, conversationId, request, "same-key");
    }

    @Test
    void shouldKeepProblemOpenWhenTaskHasNoConclusion() {
        // 1、创建问题排查任务；2、以 UNABLE_TO_CONFIRM 完成能力说明；
        // 3、验证当前 Task 完成但 Problem 仍保持原排查阶段。
        UserRequestContext userContext = new UserRequestContext("tenant-outcome", "user-outcome");
        ConversationResponse conversation = conversationManagementService.createConversationReactive(userContext,
            new CreateConversationRequest(null)).block();
        TaskStartResult task = taskPersistenceService.createTaskReactive(userContext, conversation.id(),
            new CreateTaskRequest("你会什么", null), "idem-outcome").block();

        taskPersistenceService.finishTaskReactive(task, new TaskResult(TaskStatus.COMPLETED.name(),
            "我可以使用只读工具排查线上问题", 2, null, null,
            TaskOutcome.UNABLE_TO_CONFIRM.name(), null, null, List.of(), false)).block();

        var problem = conversationMapper.findProblem(task.task().getProblemId(),
            userContext.tenantId(), userContext.userId());
        assertThat(problem.getStatus()).isEqualTo("OPEN");
        assertThat(problem.getCurrentStage()).isEqualTo("INIT");
        assertThat(taskQueryService.getOwnedTaskReactive(userContext, task.task().getId()).block().getOutcome())
            .isEqualTo(TaskOutcome.UNABLE_TO_CONFIRM.name());
    }

    @Test
    void shouldPersistWaitingDataAndRejectResolvedWithoutFinalReason() {
        // 1、验证等待确认结果持久化问题和数据；2、新建另一任务直接提交 RESOLVED；
        // 3、验证持久化边界仍会拒绝绕过证据门禁。
        UserRequestContext waitingUser = new UserRequestContext("tenant-waiting", "user-waiting");
        ConversationResponse waitingConversation = conversationManagementService.createConversationReactive(waitingUser,
            new CreateConversationRequest(null)).block();
        TaskStartResult waitingTask = taskPersistenceService.createTaskReactive(waitingUser, waitingConversation.id(),
            new CreateTaskRequest("还需要什么信息", null), "idem-waiting").block();
        String waitingData = "{\"question\":\"请确认生产环境和时间范围\"}";

        taskPersistenceService.finishTaskReactive(waitingTask, new TaskResult(TaskStatus.COMPLETED.name(),
            "请确认生产环境和时间范围", 2, null, null,
            TaskOutcome.NEED_USER_CONFIRMATION.name(), waitingData, null, List.of(), false)).block();

        var waitingProblem = conversationMapper.findProblem(waitingTask.task().getProblemId(),
            waitingUser.tenantId(), waitingUser.userId());
        assertThat(waitingProblem.getStatus()).isEqualTo("WAITING_USER");
        assertThat(waitingProblem.getCurrentStage()).isEqualTo("INIT");
        assertThat(waitingProblem.getWaitingData()).contains("生产环境");

        UserRequestContext resolvedUser = new UserRequestContext("tenant-resolved", "user-resolved");
        ConversationResponse resolvedConversation = conversationManagementService
            .createConversationReactive(resolvedUser,
            new CreateConversationRequest(null)).block();
        TaskStartResult resolvedTask = taskPersistenceService.createTaskReactive(resolvedUser,
            resolvedConversation.id(),
            new CreateTaskRequest("直接给最终原因", null), "idem-resolved").block();

        assertThatThrownBy(() -> taskPersistenceService.finishTaskReactive(resolvedTask,
            new TaskResult(TaskStatus.COMPLETED.name(), "最终原因是连接池耗尽", 1, null, null,
                TaskOutcome.RESOLVED.name(), null, null, List.of(), false)).block())
            .isInstanceOf(AgentException.class)
            .hasMessageContaining("最终原因尚未通过证据门禁");
    }

    @Test
    void shouldHideSystemPromptFromPublicMessageHistoryAndKeepPagingStable() {
        // 1、创建包含系统、用户和助手消息的任务；2、按公开接口读取历史；
        // 3、验证系统提示词不可见且分页可继续。
        UserRequestContext userContext = new UserRequestContext("tenant-history", "user-history");
        ConversationResponse conversation = conversationManagementService.createConversationReactive(userContext,
            new CreateConversationRequest(null)).block();
        TaskStartResult taskStartResult = taskPersistenceService.createTaskReactive(userContext, conversation.id(),
            new CreateTaskRequest("验证公开历史", null), "idem-history").block();

        List<MessageResponse> firstPage = queryService
            .listMessagesReactive(userContext, conversation.id(), null, 1).block();
        assertThat(firstPage).singleElement().satisfies(message -> {
            assertThat(message.role()).isEqualTo("USER");
            assertThat(message.content()).isEqualTo("验证公开历史");
        });

        List<MessageResponse> secondPage = queryService.listMessagesReactive(userContext, conversation.id(),
            firstPage.get(0).id(), 10).block();
        assertThat(secondPage).singleElement().satisfies(message -> {
            assertThat(message.role()).isEqualTo("ASSISTANT");
            assertThat(message.status()).isEqualTo("PENDING");
            assertThat(message.content()).isEmpty();
        });
        List<MessageResponse> pageAfterInternalMessage = queryService
            .listMessagesReactive(userContext, conversation.id(),
            taskStartResult.systemMessage().getId(), 10).block();
        assertThat(pageAfterInternalMessage).extracting(MessageResponse::role)
            .containsExactly("USER", "ASSISTANT");
        assertThat(Stream.concat(firstPage.stream(), secondPage.stream()))
            .noneMatch(message -> "SYSTEM".equals(message.role()));
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM conversation_message WHERE conversation_id = ? AND role = 'SYSTEM'",
            Integer.class, conversation.id())).isEqualTo(1);
        assertThat(taskStartResult.task().getSystemPromptContent()).isNotEmpty();
    }

    @Test
    void shouldReadConversationCache() {
        // 1、写入多轮消息缓存；2、只读取最近的消息轮次。
        UserRequestContext userContext = new UserRequestContext("tenant-b", "user-b");
        String conversationId = "conversation-redis";

        ConversationCacheMessage firstUser = new ConversationCacheMessage(1L, 1, "task-a", null,
            "USER", "COMPLETED", "第一轮", true);
        ConversationCacheMessage firstAssistant = new ConversationCacheMessage(2L, 2, "task-a", 1L,
            "ASSISTANT", "COMPLETED", "第一轮回答", true);
        ConversationCacheMessage secondUser = new ConversationCacheMessage(3L, 3, "task-b", 2L,
            "USER", "COMPLETED", "第二轮", true);
        ConversationCacheMessage secondAssistant = new ConversationCacheMessage(4L, 4, "task-b", 3L,
            "ASSISTANT", "COMPLETED", "第二轮回答", true);
        cacheService.appendMessagesReactive(userContext, conversationId,
            List.of(firstUser, firstAssistant, secondUser, secondAssistant)).block();
        assertThat(cacheService.loadRecentMessagesReactive(userContext, conversationId).block().userMessageCount())
            .isEqualTo(2);
        assertThat(cacheService.loadRecentMessagesReactive(userContext, conversationId).block().messages())
            .extracting(ConversationCacheMessage::content).containsExactly("第二轮", "第二轮回答");

    }

    @Test
    void shouldFailUnresponsiveTaskWithoutPollutingFollowingContext() {
        // 1、创建任务并模拟执行租约超时；2、执行失联任务处理；
        // 3、验证本轮不进入后续上下文。
        UserRequestContext userContext = new UserRequestContext("tenant-expired", "user-expired");
        ConversationResponse conversation = conversationManagementService.createConversationReactive(userContext,
            new CreateConversationRequest(null)).block();
        TaskStartResult taskStartResult = taskPersistenceService.createTaskReactive(userContext, conversation.id(),
            new CreateTaskRequest("检查失联任务", null), "idem-expired").block();
        jdbcTemplate.update(
            "UPDATE agent_task SET execution_deadline_at = DATE_SUB(NOW(), INTERVAL 1 SECOND), "
                + "heartbeat_deadline_at = DATE_ADD(NOW(), INTERVAL 30 SECOND) WHERE id = ?",
            taskStartResult.task().getId());

        assertThat(taskQueryService.findUnresponsiveTasks()).extracting(AgentTaskEntity::getId)
            .contains(taskStartResult.task().getId());

        assertThat(taskPersistenceService
            .failUnresponsiveTaskReactive(taskStartResult.task().getId()).block()).isTrue();
        assertThat(taskQueryService
            .getOwnedTaskReactive(userContext, taskStartResult.task().getId()).block().getStatus())
            .isEqualTo(TaskStatus.INTERRUPTED.name());
        assertThat(queryService.listContextMessagesReactive(conversation.id()).block()).isEmpty();
    }

    @Test
    void shouldClosePendingAndRunningToolsWithDifferentTerminalStates() {
        // 1、创建一条 PENDING 和一条 RUNNING 记录；2、模拟任务失联收尾；
        // 3、验证未开始调用与可能已发出的调用分别进入不同终态。
        UserRequestContext userContext = new UserRequestContext("tenant-tool-state", "user-tool-state");
        ConversationResponse conversation = conversationManagementService.createConversationReactive(userContext,
            new CreateConversationRequest(null)).block();
        TaskStartResult taskStartResult = taskPersistenceService.createTaskReactive(userContext, conversation.id(),
            new CreateTaskRequest("验证工具状态收敛", null), "idem-tool-state").block();
        ToolCall pendingCall = new ToolCall(
            "call-pending", "function", "service_status", "{}");
        ToolCall runningCall = new ToolCall(
            "call-running", "function", "service_status", "{}");
        ToolInvocationTarget toolCallback = org.mockito.Mockito.mock(ToolInvocationTarget.class);
        toolExecutionLifecycleService.createPendingExecutionsReactive(taskStartResult.task().getId(), List.of(
            PreparedToolExecution.executable(pendingCall, toolCallback, "{}", "schema-hash"),
            PreparedToolExecution.executable(runningCall, toolCallback, "{}", "schema-hash"))).block();
        toolExecutionLifecycleService.markRunningReactive(taskStartResult.task().getId(), runningCall.id()).block();

        taskPersistenceService.finishTaskReactive(taskStartResult, new TaskResult(TaskStatus.INTERRUPTED.name(),
            "任务中断", 1, "TASK_HEARTBEAT_TIMEOUT", "任务执行实例已失联", List.of())).block();

        assertThat(conversationMapper.listToolExecutions(taskStartResult.task().getId()))
            .extracting(ToolExecutionEntity::getToolCallId, ToolExecutionEntity::getStatus)
            .containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple("call-pending", "CANCELLED"),
                org.assertj.core.groups.Tuple.tuple("call-running", "UNKNOWN"));
    }

    @Test
    void shouldRestoreAndPhysicallyCleanExpiredDeletedConversation() {
        // 1、软删除并恢复；2、再次软删除并模拟超过保留期；3、执行物理清理。
        UserRequestContext userContext = new UserRequestContext("tenant-delete", "user-delete");
        ConversationResponse conversation = conversationManagementService.createConversationReactive(userContext,
            new CreateConversationRequest("待删除会话")).block();
        conversationManagementService.deleteConversationReactive(userContext, conversation.id()).block();
        assertThat(queryService.listConversationsReactive(userContext, "deleted", 0, 10).block())
            .extracting(ConversationResponse::id).contains(conversation.id());
        conversationManagementService.restoreConversationReactive(userContext, conversation.id()).block();
        conversationManagementService.deleteConversationReactive(userContext, conversation.id()).block();
        jdbcTemplate.update("UPDATE conversation SET deleted_at = DATE_SUB(NOW(), INTERVAL 31 DAY) WHERE id = ?",
            conversation.id());

        assertThat(conversationManagementService.deleteConversationsPastRetentionReactive().block()).isEqualTo(1);
        Integer count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM conversation WHERE id = ?", Integer.class, conversation.id());
        assertThat(count).isZero();
    }

}
