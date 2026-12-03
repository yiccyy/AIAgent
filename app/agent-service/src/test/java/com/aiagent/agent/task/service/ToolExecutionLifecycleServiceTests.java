package com.aiagent.agent.task.service;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.entity.ToolExecutionEntity;
import com.aiagent.agent.task.enums.ToolExecutionLifecycleStatus;
import com.aiagent.agent.tool.constant.ToolResultDescriptionConstants;
import com.aiagent.agent.tool.model.PreparedToolExecution;
import com.aiagent.agent.tool.api.ToolInvocationTarget;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolErrorType;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.model.ToolResultStatus;
import com.aiagent.agent.tool.service.ToolResultFormatter;
import com.aiagent.agent.tool.service.ToolResultSnapshot;
import com.aiagent.agent.tool.service.ToolResultSnapshotReference;
import com.aiagent.agent.tool.service.ToolResultSnapshotStore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * 验证工具执行生命周期的创建、原子开始和最终状态映射。
 */
@ExtendWith(MockitoExtension.class)
class ToolExecutionLifecycleServiceTests {

    @Mock
    private ConversationMapper conversationMapper;

    @Mock
    private DatabaseOperationExecutor databaseOperationExecutor;

    @Mock
    private TransactionTemplate transactionTemplate;

    @Mock
    private TransactionStatus transactionStatus;

    @Mock
    private ToolResultSnapshotStore snapshotStore;

    private ToolExecutionLifecycleService lifecycleService;

    @BeforeEach
    void setUp() {
        // 1、让数据库执行器执行测试任务；2、注入映射器和事务模板；
        // 3、创建生命周期服务。
        lenient().when(databaseOperationExecutor.executeReactive(any())).thenAnswer(invocation -> {
            Callable<Object> operation = invocation.getArgument(0);
            return Mono.fromCallable(operation);
        });
        lenient().doAnswer(invocation -> {
            Consumer<TransactionStatus> action = invocation.getArgument(0);
            action.accept(transactionStatus);
            return null;
        }).when(transactionTemplate).executeWithoutResult(any());
        lifecycleService = new ToolExecutionLifecycleService(
            conversationMapper, databaseOperationExecutor, transactionTemplate,
            new ToolResultFormatter(new tools.jackson.databind.ObjectMapper()));
    }

    @Test
    void shouldCreateEntireBatchAsPendingBeforeExecution() {
        // 1、创建一轮允许和拒绝计划；2、原子写入 PENDING；
        // 3、验证模型原始顺序与参数被保留。
        ToolInvocationTarget toolCallback = org.mockito.Mockito.mock(ToolInvocationTarget.class);
        List<PreparedToolExecution> executions = List.of(
            PreparedToolExecution.executable(
                toolCall("call-1", "{\"page\":1}"), toolCallback, "{\"page\":1}", "schema-hash"),
            PreparedToolExecution.rejected(toolCall("call-2", "{}"), ToolErrorType.TOOL_NOT_FOUND));
        StepVerifier.create(lifecycleService.createPendingExecutionsReactive("task-1", executions))
            .verifyComplete();

        ArgumentCaptor<ToolExecutionEntity> captor = ArgumentCaptor.forClass(ToolExecutionEntity.class);
        verify(conversationMapper, times(2)).insertToolExecution(captor.capture());
        assertThat(captor.getAllValues()).extracting(ToolExecutionEntity::getToolCallId)
            .containsExactly("call-1", "call-2");
        assertThat(captor.getAllValues()).extracting(ToolExecutionEntity::getStatus)
            .containsOnly(ToolExecutionLifecycleStatus.PENDING.name());
        assertThat(captor.getAllValues().get(0).getRequestedSchemaHash()).isEqualTo("schema-hash");
        assertThat(captor.getAllValues().get(0).getIdempotencyKey())
            .isEqualTo(com.aiagent.agent.tool.service.ToolIdempotencyKeyGenerator.generate("task-1", "call-1"));
        assertThat(captor.getAllValues().get(1).getRequestedSchemaHash()).isNull();
    }

    @Test
    void shouldRequirePendingStateBeforeRunning() {
        // 1、模拟 PENDING 已被其他终态收敛；2、尝试开始执行；
        // 3、验证不会重复调用外部工具。
        when(conversationMapper.markToolExecutionRunning(any(), any(), any())).thenReturn(0);

        StepVerifier.create(lifecycleService.markRunningReactive("task-1", "call-1"))
            .expectErrorSatisfies(exception -> assertThat(exception).isInstanceOf(AgentException.class)
                .hasMessageContaining("拒绝重复执行"))
            .verify();
    }

    @Test
    void shouldMapStandardResultsToLifecycleTerminalStates() {
        // 1、准备成功、超时、容量拒绝和未知结果；2、完成生命周期；
        // 3、验证终态语义准确。
        when(conversationMapper.completeToolExecution(any())).thenReturn(1);
        Flux<Void> completions = Flux.concat(
            lifecycleService.completeExecutionReactive("task-1",
                ToolExecutionResult.success("call-1", "status", ToolResultStatus.SUCCESS,
                    ToolResultDescriptionConstants.SUCCESS,
                    new tools.jackson.databind.ObjectMapper().createObjectNode().put("status", "UP"), 1)),
            lifecycleService.completeExecutionReactive("task-1", ToolExecutionResult.error(
                "call-2", "status", ToolErrorType.TIMEOUT, true, 1)),
            lifecycleService.completeExecutionReactive("task-1", ToolExecutionResult.error(
                "call-3", "status", ToolErrorType.EXECUTION_REJECTED, true, 0)),
            lifecycleService.completeExecutionReactive("task-1", ToolExecutionResult.error(
                "call-4", "status", ToolErrorType.UNKNOWN, false, 0)));
        StepVerifier.create(completions).verifyComplete();

        ArgumentCaptor<ToolExecutionEntity> captor = ArgumentCaptor.forClass(ToolExecutionEntity.class);
        verify(conversationMapper, times(4)).completeToolExecution(captor.capture());
        assertThat(captor.getAllValues()).extracting(ToolExecutionEntity::getStatus).containsExactly(
            "SUCCEEDED", "TIMEOUT", "REJECTED", "UNKNOWN");
    }

    @Test
    void shouldCloseUnfinishedExecutionsByExecutionPhase() {
        // 1、收敛尚未开始的 PENDING；2、收敛已经开始的 RUNNING；
        // 3、验证两类记录分别进入可证明的终态。
        Instant now = Instant.now();

        lifecycleService.completeUnfinishedExecutionsInCurrentTransaction("task-1", now);

        verify(conversationMapper).completePendingToolExecutions("task-1", "CANCELLED", null,
            "任务结束时工具尚未开始执行", now);
        verify(conversationMapper).completeRunningToolExecutions("task-1", "UNKNOWN", "UNKNOWN",
            "工具已进入执行阶段，但任务结束时无法确认远端最终结果", now);
    }

    @Test
    void shouldRepairMissingExecutionWithoutStartingNestedTransaction() {
        // 1、模拟工具记录未成功写入 PENDING；2、在任务收尾事务中补写完整终态；
        // 3、验证不会再次启动数据库线程池或事务。
        AgentTaskEntity task = new AgentTaskEntity();
        task.setId("task-1");
        ToolExecutionResult result = ToolExecutionResult.error(
            "call-1", "service_status", ToolErrorType.UNKNOWN, false, 0)
            .withCallDetails("{}", 10);
        when(conversationMapper.completeToolExecution(any())).thenReturn(0);
        when(conversationMapper.findToolExecution("task-1", "call-1")).thenReturn(null);

        lifecycleService.saveCompletedExecutionInCurrentTransaction(task, result, Instant.now());

        verify(conversationMapper).insertToolExecution(any());
        verifyNoInteractions(databaseOperationExecutor, transactionTemplate);
    }

    @Test
    void shouldUseSnapshotStoreForLargeResultAndKeepStoragePathSeparateFromJsonPath() {
        // 1、设置小结果上限和可用快照引用；2、收敛大工具结果；
        // 3、验证外部地址同时进入审计记录和模型结果。
        ToolCallProperties properties = new ToolCallProperties();
        properties.setMaxResultCharacters(1024);
        ToolResultFormatter formatter = new ToolResultFormatter(new tools.jackson.databind.ObjectMapper(), properties);
        ToolExecutionLifecycleService service = new ToolExecutionLifecycleService(
            conversationMapper, databaseOperationExecutor, transactionTemplate, formatter,
            snapshotStore);
        when(snapshotStore.save(any(ToolResultSnapshot.class)))
            .thenReturn(ToolResultSnapshotReference.available("object://tool-results/hash"));
        when(conversationMapper.completeToolExecution(any())).thenReturn(1);
        AgentTaskEntity task = new AgentTaskEntity();
        task.setId("task-1");
        ToolExecutionResult result = ToolExecutionResult.success("call-large", "large_tool",
            ToolResultStatus.SUCCESS, ToolResultDescriptionConstants.SUCCESS,
            new tools.jackson.databind.ObjectMapper().createObjectNode().put("content", "x".repeat(4000)), 1);

        service.saveCompletedExecutionInCurrentTransaction(task, result, Instant.now());

        ArgumentCaptor<ToolExecutionEntity> captor = ArgumentCaptor.forClass(ToolExecutionEntity.class);
        verify(conversationMapper).completeToolExecution(captor.capture());
        verify(snapshotStore).save(any(ToolResultSnapshot.class));
        assertThat(captor.getValue().getResultPath()).isEqualTo("object://tool-results/hash");
        assertThat(captor.getValue().getResultSentToModel())
            .contains("\"snapshotKey\":\"object://tool-results/hash\"");
    }

    @Test
    void shouldSaveSmallResultSnapshotAndKeepFullModelResult() {
        // 1、构造未超过展示上限的小结果；2、保存完整快照；
        // 3、验证模型同时获得完整正文和快照回读入口。
        ToolCallProperties properties = new ToolCallProperties();
        ToolResultFormatter formatter = new ToolResultFormatter(new tools.jackson.databind.ObjectMapper(), properties);
        ToolExecutionLifecycleService service = new ToolExecutionLifecycleService(
            conversationMapper, databaseOperationExecutor, transactionTemplate, formatter,
            snapshotStore);
        when(snapshotStore.save(any(ToolResultSnapshot.class)))
            .thenReturn(ToolResultSnapshotReference.available("object://tool-results/small"));
        when(conversationMapper.completeToolExecution(any())).thenReturn(1);
        AgentTaskEntity task = new AgentTaskEntity();
        task.setId("task-1");
        ToolExecutionResult result = ToolExecutionResult.success("call-small", "small_tool",
            ToolResultStatus.SUCCESS, ToolResultDescriptionConstants.SUCCESS,
            new tools.jackson.databind.ObjectMapper().createObjectNode().put("content", "small-result"), 1);

        service.saveCompletedExecutionInCurrentTransaction(task, result, Instant.now());

        ArgumentCaptor<ToolExecutionEntity> captor = ArgumentCaptor.forClass(ToolExecutionEntity.class);
        verify(conversationMapper).completeToolExecution(captor.capture());
        verify(snapshotStore).save(any(ToolResultSnapshot.class));
        assertThat(captor.getValue().getResultPath()).isEqualTo("object://tool-results/small");
        assertThat(captor.getValue().getResultSentToModel())
            .contains("small-result")
            .doesNotContain("\"snapshotKey\"")
            .doesNotContain("\"resultMode\":\"PREVIEW\"");
    }

    @Test
    void shouldSaveFailureSnapshotWithoutInventingResultBody() {
        // 1、构造没有结果正文的失败终态；2、保存统一快照；
        // 3、验证失败状态仍获得引用，同时不伪造结果内容。
        ToolExecutionLifecycleService service = new ToolExecutionLifecycleService(
            conversationMapper, databaseOperationExecutor, transactionTemplate,
            new ToolResultFormatter(new tools.jackson.databind.ObjectMapper()), snapshotStore);
        when(snapshotStore.save(any(ToolResultSnapshot.class)))
            .thenReturn(ToolResultSnapshotReference.available("object://tool-results/failure"));
        when(conversationMapper.completeToolExecution(any())).thenReturn(1);
        AgentTaskEntity task = new AgentTaskEntity();
        task.setId("task-1");
        ToolExecutionResult result = ToolExecutionResult.error(
            "call-failure", "failed_tool", ToolErrorType.TIMEOUT, true, 1);

        service.saveCompletedExecutionInCurrentTransaction(task, result, Instant.now());

        ArgumentCaptor<ToolExecutionEntity> captor = ArgumentCaptor.forClass(ToolExecutionEntity.class);
        verify(conversationMapper).completeToolExecution(captor.capture());
        verify(snapshotStore).save(any(ToolResultSnapshot.class));
        assertThat(captor.getValue().getResultPath()).isEqualTo("object://tool-results/failure");
        assertThat(captor.getValue().getResultSentToModel())
            .contains("\"result\":null")
            .doesNotContain("\"snapshotKey\"");
    }

    /** 1、创建带固定名称的工具调用；2、保留测试指定的调用标识和参数。 */
    private ToolCall toolCall(String callId, String arguments) {
        return new ToolCall(callId, "function", "service_status", arguments);
    }

}
