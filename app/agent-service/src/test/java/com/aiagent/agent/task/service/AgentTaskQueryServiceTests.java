package com.aiagent.agent.task.service;

import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.conversation.entity.ConversationEntity;
import com.aiagent.agent.problem.entity.EvidenceEntity;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.observability.TimeConsistencyMonitor;
import com.aiagent.agent.task.api.TaskTimelineResponse;
import com.aiagent.agent.task.api.TaskSummaryResponse;
import com.aiagent.agent.task.entity.AgentEventEntity;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.entity.ToolExecutionEntity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import tools.jackson.databind.ObjectMapper;

/**
 * 验证历史任务摘要的权限、耗时和阶段汇总规则。
 */
@ExtendWith(MockitoExtension.class)
class AgentTaskQueryServiceTests {

    @Mock
    private ConversationMapper conversationMapper;

    @Mock
    private DatabaseOperationExecutor databaseOperationExecutor;

    @Mock
    private TimeConsistencyMonitor timeConsistencyMonitor;

    private AgentTaskQueryService taskQueryService;

    @BeforeEach
    void setUp() {
        when(databaseOperationExecutor.executeReactive(any())).thenAnswer(invocation -> {
            Callable<Object> operation = invocation.getArgument(0);
            return Mono.fromCallable(operation);
        });
        taskQueryService = new AgentTaskQueryService(
            conversationMapper, databaseOperationExecutor, new ObjectMapper(), Clock.systemUTC(),
            timeConsistencyMonitor);
    }

    @Test
    void shouldBuildTaskSummaryWithOrderedUniqueStagesAndServerElapsedTime() {
        // 1、准备一个已结束任务和阶段事件；2、按事件顺序去重阶段；
        // 3、验证服务端耗时。
        UserRequestContext userContext = new UserRequestContext("tenant-1", "user-1");
        Instant startedAt = Instant.parse("2026-09-01T10:00:00Z");
        AgentTaskEntity task = task("task-1", "COMPLETED", startedAt, startedAt.plusSeconds(26));
        when(conversationMapper.findConversation("conversation-1", "tenant-1", "user-1"))
            .thenReturn(conversation("conversation-1"));
        when(conversationMapper.listTasks("conversation-1", "tenant-1", "user-1", 100))
            .thenReturn(List.of(task));
        AgentEventEntity generationEvent = event("task-1", 4, "生成回答");
        when(conversationMapper.listTaskEvents(List.of("task-1"))).thenReturn(List.of(
            event("task-1", 1, "理解问题"),
            event("task-1", 2, "检索知识"),
            event("task-1", 3, "检索知识"), generationEvent));

        StepVerifier.create(taskQueryService.listOwnedTaskSummariesReactive(userContext, "conversation-1", 100))
            .assertNext(items -> {
                TaskSummaryResponse summary = items.get(0);
                assertThat(summary.taskId()).isEqualTo("task-1");
                assertThat(summary.elapsedMillis()).isEqualTo(26_000L);
                assertThat(summary.thinkingElapsedMillis()).isEqualTo(26_000L);
                assertThat(summary.stages()).containsExactly("理解问题", "检索知识", "生成回答");
            })
            .verifyComplete();
    }

    @Test
    void shouldStopThinkingElapsedTimeWhenGenerationStarts() {
        // 1、准备生成阶段发生在任务第九秒的事件；2、读取历史摘要；
        // 3、验证生成阶段不计入思考耗时。
        UserRequestContext userContext = new UserRequestContext("tenant-1", "user-1");
        Instant startedAt = Instant.parse("2026-09-01T10:00:00Z");
        AgentTaskEntity task = task("task-1", "COMPLETED", startedAt, startedAt.plusSeconds(26));
        AgentEventEntity generationEvent = event("task-1", 1, "正在生成回答");
        generationEvent.setCreatedAt(startedAt.plusSeconds(9));
        when(conversationMapper.findConversation("conversation-1", "tenant-1", "user-1"))
            .thenReturn(conversation("conversation-1"));
        when(conversationMapper.listTasks("conversation-1", "tenant-1", "user-1", 100))
            .thenReturn(List.of(task));
        when(conversationMapper.listTaskEvents(List.of("task-1"))).thenReturn(List.of(generationEvent));

        StepVerifier.create(taskQueryService.listOwnedTaskSummariesReactive(userContext, "conversation-1", 100))
            .assertNext(items -> assertThat(items.get(0).thinkingElapsedMillis()).isEqualTo(9_000L))
            .verifyComplete();
    }

    @Test
    void shouldRejectTaskSummaryQueryForAnotherUsersConversation() {
        // 1、模拟会话不属于当前用户；2、验证查询在读取任务前直接拒绝。
        UserRequestContext userContext = new UserRequestContext("tenant-1", "user-1");
        when(conversationMapper.findConversation("conversation-1", "tenant-1", "user-1"))
            .thenReturn(null);

        StepVerifier.create(taskQueryService.listOwnedTaskSummariesReactive(userContext, "conversation-1", 100))
            .expectErrorMessage("会话不存在")
            .verify();
    }

    @Test
    void shouldBuildSafeTimelineWithToolStatusAndEvidenceCount() {
        // 1、准备阶段、工具和证据；2、读取任务时间线；3、验证不返回原始工具结果。
        UserRequestContext userContext = new UserRequestContext("tenant-1", "user-1");
        Instant startedAt = Instant.parse("2026-09-01T10:00:00Z");
        AgentTaskEntity task = task("task-1", "COMPLETED", startedAt, startedAt.plusSeconds(26));
        ToolExecutionEntity tool = new ToolExecutionEntity();
        tool.setId(10L);
        tool.setTaskId("task-1");
        tool.setToolCallId("call-1");
        tool.setToolName("rag.search_knowledge");
        tool.setStatus("SUCCEEDED");
        tool.setResultSentToModel("{\"result\":\"内部内容\"}");
        tool.setDurationMs(120L);
        EvidenceEntity evidence = new EvidenceEntity();
        evidence.setId(20L);
        evidence.setTaskId("task-1");
        evidence.setToolExecutionId(10L);
        when(conversationMapper.findTask("task-1", "tenant-1", "user-1")).thenReturn(task);
        when(conversationMapper.listTaskEvents(List.of("task-1"))).thenReturn(List.of(
            event("task-1", 1, "检索知识"), toolStartEvent("task-1", 2, "call-1", "检索知识")));
        when(conversationMapper.listToolExecutions("task-1")).thenReturn(List.of(tool));
        when(conversationMapper.listEvidence("task-1")).thenReturn(List.of(evidence));

        StepVerifier.create(taskQueryService.getOwnedTaskTimelineReactive(userContext, "task-1"))
            .assertNext(timeline -> {
                TaskTimelineResponse response = timeline;
                assertThat(response.getElapsedMillis()).isEqualTo(26_000L);
                assertThat(response.getSteps()).hasSize(1);
                assertThat(response.getSteps().get(0).getTitle()).isEqualTo("检索知识");
                assertThat(response.getSteps().get(0).getTools().get(0).getDisplayName())
                    .isEqualTo("检索知识库");
                assertThat(response.getSteps().get(0).getTools().get(0).getToolName()).isNull();
                assertThat(response.getSteps().get(0).getTools().get(0).getEvidenceCount()).isEqualTo(1);
                assertThat(response.getSteps().get(0).getTools().get(0).getSummary()).contains("1 条证据");
            })
            .verifyComplete();
    }

    /** 创建测试会话，保证任务查询先通过所有权校验。 */
    private ConversationEntity conversation(String id) {
        ConversationEntity conversation = new ConversationEntity();
        conversation.setId(id);
        return conversation;
    }

    /** 创建测试任务，使用终态时间验证服务端耗时计算不依赖客户端时间。 */
    private AgentTaskEntity task(String id, String status, Instant startedAt, Instant completedAt) {
        AgentTaskEntity task = new AgentTaskEntity();
        task.setId(id);
        task.setStatus(status);
        task.setStartedAt(startedAt);
        task.setCompletedAt(completedAt);
        return task;
    }

    /** 创建带阶段的可靠任务事件载荷。 */
    private AgentEventEntity event(String taskId, long sequence, String stage) {
        AgentEventEntity event = new AgentEventEntity();
        event.setId(sequence);
        event.setTaskId(taskId);
        event.setEventSequence(sequence);
        event.setEventData("{\"type\":\"STAGE_CHANGED\",\"taskId\":\""
            + taskId + "\",\"stage\":\"" + stage + "\"}");
        return event;
    }

    /** 创建带工具关联的开始事件，验证工具可以归入用户展示阶段。 */
    private AgentEventEntity toolStartEvent(String taskId, long sequence, String toolCallId, String stage) {
        AgentEventEntity event = event(taskId, sequence, stage);
        event.setEventData("{\"type\":\"TOOL_CALL_STARTED\",\"taskId\":\""
            + taskId + "\",\"toolCallId\":\"" + toolCallId + "\",\"stage\":\""
            + stage + "\"}");
        return event;
    }
}
