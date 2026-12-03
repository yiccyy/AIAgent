package com.aiagent.agent.task.service;

import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.config.properties.AppProperties.AgentPromptProperties;
import com.aiagent.agent.config.properties.AppProperties.AgentTaskProperties;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.observability.HarnessLogCapture;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.model.TaskResult;
import com.aiagent.agent.task.model.TaskStartResult;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 使用真实事务回调验证提交、回滚和重复收尾的日志语义，不需要外部数据库。 */
class TaskLoggingTests {

    private final ConversationMapper mapper = mock(ConversationMapper.class);
    private final DatabaseOperationExecutor executor = mock(DatabaseOperationExecutor.class);
    private final TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(
        new DriverManagerDataSource("jdbc:h2:mem:harness-log-test", "sa", "")));
    private final AgentTaskEntity task = new AgentTaskEntity();
    private AgentTaskPersistenceService service;

    @BeforeEach
    void setUp() {
        // 1、同线程执行数据库回调；2、提供最小任务；3、使用真实事务模板触发提交和回滚。
        when(executor.execute(any())).thenAnswer(invocation -> ((Callable<?>) invocation.getArgument(0)).call());
        task.setId("task-log-test");
        task.setConversationId("conversation-test");
        task.setStatus("RUNNING");
        task.setStartedAt(Instant.now().minusSeconds(1));
        when(mapper.lockTask(task.getId())).thenReturn(task);
        when(mapper.completeTask(any(), any(), anyInt(), any(), any(), any(), any(), any())).thenReturn(1);
        service = new AgentTaskPersistenceService(mapper, executor, transaction, new AgentPromptProperties(),
            new AgentTaskProperties(), mock(ToolExecutionLifecycleService.class), Clock.systemDefaultZone(),
            mock(com.aiagent.agent.conversation.service.ConversationEventPersistenceService.class));
    }

    @Test
    void shouldLogTerminalStateOnlyAfterCommit() {
        try (HarnessLogCapture capture = new HarnessLogCapture()) {
            transaction.executeWithoutResult(status -> {
                assertThat(service.finishTask(start(), failure())).isTrue();
                assertThat(capture.events("TASK_FINISHED")).isEmpty();
            });
            assertThat(capture.events("TASK_FINISHED")).singleElement().satisfies(event -> {
                assertThat(event.path("status").asText()).isEqualTo("FAILED");
                assertThat(event.path("errorCode").asText()).isEqualTo("MODEL_ERROR");
                assertThat(event.path("durationMs").asLong()).isGreaterThanOrEqualTo(0);
            });
            assertThat(String.join("", capture.messages())).doesNotContain("私密回答", "私密异常");
        }
    }

    @Test
    void shouldNotLogRolledBackTerminalState() {
        try (HarnessLogCapture capture = new HarnessLogCapture()) {
            transaction.executeWithoutResult(status -> {
                service.finishTask(start(), failure());
                status.setRollbackOnly();
            });
            assertThat(capture.events("TASK_FINISHED")).isEmpty();
        }
    }

    @Test
    void shouldNotLogWhenTaskWasAlreadyFinished() {
        task.setStatus("FAILED");
        try (HarnessLogCapture capture = new HarnessLogCapture()) {
            assertThat(service.finishTask(start(), failure())).isFalse();
            assertThat(capture.events("TASK_FINISHED")).isEmpty();
        }
    }

    /** 创建无业务正文的任务关联对象。 */
    private TaskStartResult start() {
        return TaskStartResult.created(task, null, null, null);
    }

    /** 故意设置敏感正文，验证日志只能记录状态、次数和错误码。 */
    private TaskResult failure() {
        return new TaskResult("FAILED", "私密回答", 2, "MODEL_ERROR", "私密异常", List.of());
    }
}
