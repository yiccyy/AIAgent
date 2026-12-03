package com.aiagent.agent.context;

import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.conversation.cache.ProblemContextData;
import com.aiagent.agent.conversation.entity.ProblemContextEntity;
import com.aiagent.agent.conversation.enums.ConversationMode;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.conversation.repository.ProblemContextMapper;
import com.aiagent.agent.conversation.service.ProblemContextCacheService;
import com.aiagent.agent.conversation.service.ToolSummaryCodec;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.tool.model.ToolCallLimitTracker;
import com.aiagent.agent.tool.service.ToolCallComparisonKeyGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 使用真实 SQL 和事务验证最新压缩记录、竞争保护及数据库回源，不依赖外部模型。 */
class ProblemContextPersistenceTests {
    private final ObjectMapper json = new ObjectMapper();
    private final UserRequestContext user = new UserRequestContext("tenant", "user");
    private final ProblemContextCacheService cache = mock(ProblemContextCacheService.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-09-20T00:00:00Z"), ZoneOffset.UTC);
    private JdbcTemplate jdbc;
    private ProblemContextService service;
    private ProblemContextMapper mapper;
    private DatabaseOperationExecutor database;

    @BeforeEach
    void prepareDatabase() throws Exception {
        DriverManagerDataSource source = new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(source);
        createTables();
        SqlSessionFactoryBean factory = new SqlSessionFactoryBean();
        factory.setDataSource(source);
        Configuration configuration = new Configuration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.addMapper(ProblemContextMapper.class);
        configuration.addMapper(ConversationMapper.class);
        factory.setConfiguration(configuration);
        SqlSessionTemplate session = new SqlSessionTemplate(factory.getObject());
        mapper = session.getMapper(ProblemContextMapper.class);
        database = mock(DatabaseOperationExecutor.class);
        when(database.execute(any())).thenAnswer(invocation -> ((Callable<?>) invocation.getArgument(0)).call());
        service = new ProblemContextService(mapper, session.getMapper(ConversationMapper.class), database,
            new TransactionTemplate(new DataSourceTransactionManager(source)), cache, new ProblemContextCodec(json),
            new ProblemHistoryBuilder(), clock);
        service.setSummaryService(new ProblemSummaryService(mapper, session.getMapper(ConversationMapper.class),
            new ToolSummaryCodec(json), new ProblemContextCodec(json), new ProblemHistoryBuilder(), json));
        jdbc.update("INSERT INTO conversation VALUES ('conversation')");
        jdbc.update("INSERT INTO problem VALUES ('problem', 'conversation', 'tenant', 'user')");
        jdbc.update("""
            INSERT INTO agent_task VALUES ('task', 'conversation', 'problem', 'tenant', 'user', 'RUNNING',
                FALSE, 'executor', 1, '2026-09-21 00:00:00', '2026-09-21 00:00:00')
            """);
    }

    @Test
    void shouldSaveReplaceAndRejectLateWriterWithoutOverwritingNewContent() {
        AgentExecutionContext first = context(0, 3);
        service.save(first, List.of(LlmMessage.user("第一次压缩")));
        assertThat(first.getHistoryVersion()).isEqualTo(1);
        assertThat(mapper.find("conversation", "problem").getHistoryJson()).contains("第一次压缩");
        service.save(first, List.of(LlmMessage.user("相同位置再次压缩")));
        assertThat(first.getHistoryVersion()).isEqualTo(2);
        assertThatThrownBy(() -> service.save(context(1, 3), List.of(LlmMessage.user("旧任务结果"))))
            .hasMessageContaining("不能覆盖");
        assertThat(mapper.find("conversation", "problem").getHistoryJson()).contains("相同位置再次压缩");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM problem_context", Integer.class)).isEqualTo(1);
    }

    @Test
    void shouldKeepPreviousDataWhenPositionMovesBackOrTaskLosesAuthority() {
        service.save(context(0, 5), List.of(LlmMessage.user("已保存")));
        assertThatThrownBy(() -> service.save(context(1, 4), List.of(LlmMessage.user("位置倒退"))))
            .hasMessageContaining("保存冲突");
        jdbc.update("UPDATE agent_task SET execution_version = 2");
        assertThatThrownBy(() -> service.save(context(1, 6), List.of(LlmMessage.user("旧执行权"))))
            .hasMessageContaining("失去执行权");
        jdbc.update("UPDATE agent_task SET execution_version = 1, cancel_requested = TRUE");
        assertThatThrownBy(() -> service.save(context(1, 6), List.of(LlmMessage.user("取消后写入"))))
            .hasMessageContaining("失去执行权");
        assertThat(mapper.find("conversation", "problem").getCoveredEventSequence()).isEqualTo(5);
    }

    @Test
    void shouldLoadOnlyNewEventsAndThenUseRedisWithoutDatabaseRead() {
        service.save(context(0, 3), List.of(LlmMessage.user("压缩内容")));
        addEvent(4, "problem", "task", "ASSISTANT_MESSAGE", "最后回答");
        addEvent(5, "other", "other-task", "USER_MESSAGE", "其他问题不能带入");
        addEvent(6, "problem", "task-b", "USER_MESSAGE", "继续排查");
        AgentTaskEntity task = task(6);
        when(cache.load(user, "conversation", "problem", 6)).thenReturn(Optional.empty());
        ProblemContextData restored = service.load(user, task);
        assertThat(restored.getEvents()).extracting(event -> event.getSequenceNo()).containsExactly(4L, 6L);
        assertThat(service.messages(restored)).extracting(LlmMessage::content)
            .containsExactly("压缩内容", "最后回答", "继续排查");
        verify(cache).replace(user, restored);
        clearInvocations(database);
        when(cache.load(user, "conversation", "problem", 6)).thenReturn(Optional.of(restored));
        service.load(user, task);
        verifyNoInteractions(database);
    }

    @Test
    void shouldRebuildCorruptedContentAndRejectCrossProblemCache() {
        service.save(context(0, 1), List.of(LlmMessage.user("保存前历史")));
        jdbc.update("UPDATE problem_context SET history_json = '{broken'");
        addEvent(1, "problem", "task", "USER_MESSAGE", "原始历史仍在");
        addEvent(2, "problem", "task-b", "USER_MESSAGE", "当前输入");
        ProblemContextEntity wrong = new ProblemContextEntity();
        wrong.setProblemId("other");
        when(cache.load(user, "conversation", "problem", 2))
            .thenReturn(Optional.of(new ProblemContextData(wrong, List.of(), 2)));
        ProblemContextData restored = service.load(user, task(2));
        assertThat(service.messages(restored)).extracting(LlmMessage::content)
            .containsExactly("原始历史仍在", "当前输入");
        assertThat(restored.getContext().getVersion()).isEqualTo(1);
        verify(cache).invalidate(user, "conversation", "problem");
    }

    @Test
    void shouldNotPublishCacheOrAdvanceVersionWhenDatabaseWriteFails() {
        AgentExecutionContext context = context(0, 1);
        jdbc.execute("DROP TABLE problem_context");
        assertThatThrownBy(() -> service.save(context, List.of(LlmMessage.user("保存失败"))))
            .isInstanceOf(RuntimeException.class);
        assertThat(context.getHistoryVersion()).isZero();
        verifyNoInteractions(cache);
    }

    @Test
    void shouldRestoreBothSummariesAndRecentMessagesWithoutRecompressingOldHistory() {
        addMessage(20, "problem", "old-task", "USER", "旧问题原文");
        addMessage(21, "problem", "old-task", "ASSISTANT", "旧回答原文");
        addEvent(1, "problem", "old-task", "USER_MESSAGE", "旧问题原文");
        addEvent(2, "problem", "old-task", "ASSISTANT_MESSAGE", "旧回答原文");
        addEvent(3, "problem", "task-b", "USER_MESSAGE", "最近问题");
        addSummary("已有对话摘要", toolSummary("problem"), 21);
        ProblemContextData restored = service.load(user, task(3));
        assertThat(service.messages(restored)).extracting(LlmMessage::content).containsExactly(
            ProblemContextCodec.SUMMARY_PREFIX + "已有对话摘要",
            new ToolSummaryCodec(json).renderForModel(toolSummary("problem"), "problem"), "最近问题");
        assertThat(restored.getContext().getCoveredEventSequence()).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM problem_context", Integer.class)).isZero();
        // 摘要组装结果进入同一个问题缓存，后续命中不会重新查库或生成摘要。
        when(cache.load(user, "conversation", "problem", 3)).thenReturn(Optional.of(restored));
        clearInvocations(database);
        service.load(user, task(3));
        verifyNoInteractions(database);
    }

    @Test
    void shouldPreferSavedFullContextAndNeverAppendOldSummariesAgain() {
        service.save(context(0, 2), List.of(LlmMessage.user("完整压缩内容")));
        addMessage(20, "problem", "old-task", "USER", "旧原文");
        addSummary("旧对话摘要不应重复加入", toolSummary("problem"), 20);
        addEvent(3, "problem", "task-b", "USER_MESSAGE", "当前问题");
        assertThat(service.messages(service.load(user, task(3)))).extracting(LlmMessage::content)
            .containsExactly("完整压缩内容", "当前问题");
    }

    @Test
    void shouldReuseToolSummaryAloneAndKeepUncoveredDialogue() {
        addSummary("", toolSummary("problem"), 0);
        addEvent(1, "problem", "old-task", "USER_MESSAGE", "没有对话摘要覆盖的内容");
        addEvent(2, "problem", "task-b", "USER_MESSAGE", "当前问题");
        assertThat(service.messages(service.load(user, task(2)))).extracting(LlmMessage::content)
            .containsExactly(new ToolSummaryCodec(json).renderForModel(toolSummary("problem"), "problem"),
                "没有对话摘要覆盖的内容", "当前问题");
    }

    @Test
    void shouldNotUseSummaryThatContainsAnotherProblem() {
        addMessage(10, "other", "other-task", "USER", "其他问题的内容");
        addMessage(20, "problem", "old-task", "USER", "当前问题的历史");
        addSummary("混合两个问题的摘要", toolSummary("other"), 20);
        addEvent(1, "problem", "old-task", "USER_MESSAGE", "当前问题的历史");
        addEvent(2, "problem", "task-b", "USER_MESSAGE", "当前输入");
        assertThat(service.messages(service.load(user, task(2)))).extracting(LlmMessage::content)
            .containsExactly("当前问题的历史", "当前输入");
    }

    @Test
    void shouldKeepEveryMessageAfterSummaryEvenBeyondRecentRoundLimit() {
        addMessage(20, "problem", "old-task", "USER", "旧问题");
        addEvent(1, "problem", "old-task", "USER_MESSAGE", "旧问题");
        addSummary("旧问题摘要", "", 20);
        for (int index = 2; index <= 31; index++) {
            addEvent(index, "problem", "task-" + index, "USER_MESSAGE", "未覆盖的问题" + index);
        }
        var messages = service.messages(service.load(user, task(31)));
        assertThat(messages).hasSize(31);
        assertThat(messages).extracting(LlmMessage::content)
            .startsWith(ProblemContextCodec.SUMMARY_PREFIX + "旧问题摘要", "未覆盖的问题2")
            .endsWith("未覆盖的问题31");
    }

    @Test
    void shouldNotUseSummaryBeyondTheFixedRestorePosition() {
        addMessage(20, "problem", "future-task", "USER", "未来输入");
        addSummary("包含未来内容的摘要", "", 20);
        addEvent(1, "problem", "task-b", "USER_MESSAGE", "当前输入");
        addEvent(2, "problem", "future-task", "USER_MESSAGE", "未来输入");
        assertThat(service.messages(service.load(user, task(1)))).extracting(LlmMessage::content)
            .containsExactly("当前输入");
    }

    /** 模拟现有摘要覆盖的普通消息，它使用独立于事件序号的消息序号。 */
    private void addMessage(long sequence, String problem, String task, String role, String content) {
        jdbc.update("INSERT INTO conversation_message VALUES ('conversation', ?, ?, ?, ?, ?, 1, 'COMPLETED')",
            problem, task, sequence, role, content);
    }

    /** 保存已有摘要，不生成新的压缩记录。 */
    private void addSummary(String summary, String toolSummary, long lastMessage) {
        jdbc.update("INSERT INTO conversation_summary VALUES (1, 'conversation', ?, ?, ?, 2, CURRENT_TIMESTAMP)",
            summary, toolSummary, lastMessage);
    }

    /** 生成带明确问题归属的现有结构化工具摘要。 */
    private String toolSummary(String problem) {
        return "{\"problemId\":\"" + problem + "\",\"completedChecks\":[{\"groupKey\":\"logs\","
            + "\"text\":\"已经检查日志\",\"toolCallIds\":[\"call-1\"]}]}";
    }

    /** 仅创建本组测试实际使用的字段，MyBatis SQL 和事务使用生产实现。 */
    private void createTables() {
        jdbc.execute("CREATE TABLE conversation (id VARCHAR(36) PRIMARY KEY)");
        jdbc.execute("""
            CREATE TABLE problem (id VARCHAR(36) PRIMARY KEY, conversation_id VARCHAR(36),
                tenant_id VARCHAR(64), user_id VARCHAR(64))
            """);
        jdbc.execute("""
            CREATE TABLE agent_task (id VARCHAR(36) PRIMARY KEY, conversation_id VARCHAR(36), problem_id VARCHAR(36),
                tenant_id VARCHAR(64), user_id VARCHAR(64), status VARCHAR(20), cancel_requested BOOLEAN,
                current_executor_id VARCHAR(64), execution_version BIGINT,
                execution_deadline_at TIMESTAMP, heartbeat_deadline_at TIMESTAMP)
            """);
        jdbc.execute("""
            CREATE TABLE problem_context (problem_id VARCHAR(36) PRIMARY KEY, conversation_id VARCHAR(36),
                history_json CLOB, tool_summary CLOB, covered_event_sequence BIGINT, version BIGINT,
                format_version INT, updated_at TIMESTAMP)
            """);
        jdbc.execute("""
            CREATE TABLE conversation_event (sequence_no BIGINT, conversation_id VARCHAR(36), problem_id VARCHAR(36),
                task_id VARCHAR(36), event_type VARCHAR(32), tool_call_id VARCHAR(160), content CLOB)
            """);
        jdbc.execute("CREATE TABLE tool_execution (task_id VARCHAR(36), tool_call_id VARCHAR(160), result_path CLOB)");
        createSummaryTables();
    }

    /** 保留现有摘要表的消息位置语义，测试消息序号与事件序号不相等的情况。 */
    private void createSummaryTables() {
        jdbc.execute("""
            CREATE TABLE conversation_message (conversation_id VARCHAR(36), problem_id VARCHAR(36),
                task_id VARCHAR(36), sequence_no BIGINT, role VARCHAR(20), content CLOB,
                included_in_context INT, status VARCHAR(20))
            """);
        jdbc.execute("""
            CREATE TABLE conversation_summary (id BIGINT PRIMARY KEY, conversation_id VARCHAR(36),
                content CLOB, tool_summary CLOB, last_summarized_sequence BIGINT,
                summarized_message_count INT, created_at TIMESTAMP)
            """);
    }

    /** 构造已完成鉴权的任务读取参数。 */
    private AgentTaskEntity task(long sequence) {
        AgentTaskEntity task = new AgentTaskEntity();
        task.setId("task-b");
        task.setConversationId("conversation");
        task.setProblemId("problem");
        task.setContextEventSequence(sequence);
        return task;
    }

    /** 添加原始事件，压缩历史不会修改这些记录。 */
    private void addEvent(long sequence, String problem, String task, String type, String content) {
        jdbc.update("INSERT INTO conversation_event VALUES (?, 'conversation', ?, ?, ?, NULL, ?)",
            sequence, problem, task, type, content);
    }

    /** 构造携带执行权、保存版本和处理位置的上下文。 */
    private AgentExecutionContext context(long version, long sequence) {
        AgentExecutionContext context = new AgentExecutionContext("task", "conversation", 1L, 2L, List.of(),
            ConversationMode.PROBLEM, "problem", "executor", 1, System.nanoTime(),
            new ToolCallLimitTracker(new ToolCallProperties(), new ToolCallComparisonKeyGenerator(json)));
        context.initializeHistory(user, version, sequence);
        return context;
    }
}
