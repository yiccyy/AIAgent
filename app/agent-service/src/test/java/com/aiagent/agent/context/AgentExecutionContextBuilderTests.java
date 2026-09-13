package com.aiagent.agent.context;

import com.aiagent.agent.config.properties.AppProperties.ConversationProperties;
import com.aiagent.agent.config.properties.AppProperties.ToolCallProperties;
import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.conversation.cache.ConversationCacheData;
import com.aiagent.agent.conversation.cache.ConversationCacheMessage;
import com.aiagent.agent.conversation.entity.ConversationMessageEntity;
import com.aiagent.agent.conversation.entity.ConversationSummaryEntity;
import com.aiagent.agent.conversation.service.ConversationCacheService;
import com.aiagent.agent.conversation.service.ConversationQueryService;
import com.aiagent.agent.conversation.service.ConversationSummaryService;
import com.aiagent.agent.conversation.service.ToolSummaryCodec;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.model.TaskStartResult;
import com.aiagent.agent.tool.service.ToolCallComparisonKeyGenerator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import com.aiagent.agent.llm.model.LlmMessage;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import tools.jackson.databind.ObjectMapper;

/**
 * 验证后端上下文组装只使用摘要、成功历史和当前消息。
 */
class AgentExecutionContextBuilderTests {

    @Test
    void shouldExcludeFailedAssistantAndAppendCurrentUserMessage() {
        // 1、准备包含成功和失败回答的 Redis 缓存；2、组装上下文；
        // 3、验证失败回答被排除。
        ConversationCacheService cacheService = mock(ConversationCacheService.class);
        ConversationQueryService queryService = mock(ConversationQueryService.class);
        ConversationSummaryService summaryService = mock(ConversationSummaryService.class);
        ConversationProperties conversationProperties = new ConversationProperties();
        ToolCallProperties toolCallProperties = new ToolCallProperties();
        ToolCallComparisonKeyGenerator comparisonKeyGenerator = new ToolCallComparisonKeyGenerator(new ObjectMapper());
        AgentExecutionContextBuilder contextBuilder = new AgentExecutionContextBuilder(cacheService,
            queryService, summaryService, conversationProperties, toolCallProperties,
            comparisonKeyGenerator, new ContextTokenEstimator(), new ToolSummaryCodec(new ObjectMapper()),
            Clock.fixed(Instant.parse("2026-09-12T12:34:56Z"), ZoneOffset.UTC));
        TaskStartResult taskStartResult = taskStartResult();
        ConversationCacheData cacheData = new ConversationCacheData(List.of(
            cacheMessage(1L, 1, "USER", "COMPLETED", "旧问题", true),
            cacheMessage(2L, 2, "ASSISTANT", "COMPLETED", "旧回答", true),
            cacheMessage(3L, 3, "USER", "COMPLETED", "失败问题", false),
            cacheMessage(4L, 4, "ASSISTANT", "FAILED", "不完整回答", false)
        ), 2, "更早的已确认信息摘要", 0);
        when(cacheService.loadRecentMessagesReactive(new UserRequestContext("tenant", "user"), "conversation"))
            .thenReturn(Mono.just(cacheData));

        Mono<AgentExecutionContext> result = contextBuilder.buildContextReactive(
            new UserRequestContext("tenant", "user"), taskStartResult);

        StepVerifier.create(result).assertNext(context -> {
            String expectedRuntimeTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss XXX")
                .format(Instant.parse("2026-09-12T12:34:56Z").atZone(ZoneId.systemDefault()));
            assertThat(context.getMessages()).extracting(LlmMessage::role)
                .containsExactly(LlmMessage.Role.SYSTEM, LlmMessage.Role.SYSTEM, LlmMessage.Role.USER,
                    LlmMessage.Role.ASSISTANT, LlmMessage.Role.SYSTEM, LlmMessage.Role.USER);
            assertThat(context.getMessages()).extracting(LlmMessage::content)
                .doesNotContain("失败问题", "不完整回答")
                .contains("当前系统时间：" + expectedRuntimeTime + "（系统时区："
                    + ZoneId.systemDefault().getId() + "）。"
                    + "仅用于理解相对时间表达，不代表用户已经提供的事实。")
                .endsWith("当前问题");
        }).verifyComplete();
    }

    @Test
    void shouldRebuildCacheWithCompletedContextMessagesOnly() {
        ConversationCacheService cacheService = mock(ConversationCacheService.class);
        ConversationQueryService queryService = mock(ConversationQueryService.class);
        ConversationSummaryService summaryService = mock(ConversationSummaryService.class);
        ConversationProperties conversationProperties = new ConversationProperties();
        ToolCallProperties toolCallProperties = new ToolCallProperties();
        ToolCallComparisonKeyGenerator comparisonKeyGenerator = new ToolCallComparisonKeyGenerator(new ObjectMapper());
        AgentExecutionContextBuilder contextBuilder = new AgentExecutionContextBuilder(cacheService,
            queryService, summaryService, conversationProperties, toolCallProperties,
            comparisonKeyGenerator, new ContextTokenEstimator(), new ToolSummaryCodec(new ObjectMapper()),
            Clock.systemUTC());
        TaskStartResult taskStartResult = taskStartResult();
        ConversationMessageEntity completedUser = databaseMessage(1, "USER", "历史问题", true, "COMPLETED");
        ConversationMessageEntity pendingAssistant = databaseMessage(2, "ASSISTANT",
            "未完成回答", false, "PENDING");
        ConversationMessageEntity completedAssistant = databaseMessage(3, "ASSISTANT",
            "历史回答", true, "COMPLETED");
        when(cacheService.loadRecentMessagesReactive(any(UserRequestContext.class), eq("conversation")))
            .thenReturn(Mono.just(ConversationCacheData.empty()));
        when(queryService.listAllMessagesReactive("conversation"))
            .thenReturn(Mono.just(List.of(completedUser, pendingAssistant, completedAssistant)));
        when(queryService.findLatestSummaryReactive("conversation"))
            .thenReturn(Mono.just(Optional.empty()));
        when(cacheService.rebuildCacheReactive(any(UserRequestContext.class), eq("conversation"), anyList(),
            isNull(), eq(0L)))
            .thenReturn(Mono.empty());

        StepVerifier.create(contextBuilder.buildContextReactive(new UserRequestContext("tenant", "user"),
            taskStartResult))
            .expectNextCount(1).verifyComplete();

        ArgumentCaptor<List<ConversationCacheMessage>> messages = ArgumentCaptor.forClass(List.class);
        verify(cacheService).rebuildCacheReactive(any(UserRequestContext.class), eq("conversation"), messages.capture(),
            isNull(), eq(0L));
        assertThat(messages.getValue()).extracting(ConversationCacheMessage::content)
            .containsExactly("历史问题", "历史回答");
    }

    @Test
    void shouldExcludeMessagesFromOtherProblemInProblemMode() {
        // 1、准备同一会话下两个 Problem 的历史；2、构建当前 Problem 上下文；
        // 3、确认旧问题事实不会进入当前模型请求。
        ConversationCacheService cacheService = mock(ConversationCacheService.class);
        ConversationQueryService queryService = mock(ConversationQueryService.class);
        ConversationSummaryService summaryService = mock(ConversationSummaryService.class);
        ConversationProperties conversationProperties = new ConversationProperties();
        ToolCallProperties toolCallProperties = new ToolCallProperties();
        AgentExecutionContextBuilder contextBuilder = new AgentExecutionContextBuilder(cacheService, queryService,
            summaryService, conversationProperties, toolCallProperties,
            new ToolCallComparisonKeyGenerator(new ObjectMapper()), new ContextTokenEstimator(),
            new ToolSummaryCodec(new ObjectMapper()), Clock.systemUTC());
        TaskStartResult taskStart = taskStartResult();
        taskStart.task().setProblemId("problem-current");
        when(cacheService.loadRecentMessagesReactive(any(UserRequestContext.class), eq("conversation")))
            .thenReturn(Mono.just(ConversationCacheData.empty()));
        ConversationMessageEntity oldFact = databaseMessage(1, "USER", "旧问题事实", true, "COMPLETED");
        oldFact.setProblemId("problem-old");
        ConversationMessageEntity oldConclusion = databaseMessage(2, "ASSISTANT", "旧问题结论", true, "COMPLETED");
        oldConclusion.setProblemId("problem-old");
        ConversationMessageEntity currentHistory = databaseMessage(3, "USER", "当前问题历史", true, "COMPLETED");
        currentHistory.setProblemId("problem-current");
        when(queryService.listAllMessagesReactive("conversation"))
            .thenReturn(Mono.just(List.of(oldFact, oldConclusion, currentHistory)));
        ConversationSummaryEntity conversationSummary = new ConversationSummaryEntity();
        conversationSummary.setLastSummarizedSequence(100L);
        when(queryService.findLatestSummaryReactive("conversation"))
            .thenReturn(Mono.just(Optional.of(conversationSummary)));
        when(cacheService.rebuildCacheReactive(any(UserRequestContext.class), eq("conversation"), anyList(),
            isNull(), eq(100L))).thenReturn(Mono.empty());

        StepVerifier.create(contextBuilder.buildContextReactive(new UserRequestContext("tenant", "user"), taskStart))
            .assertNext(context -> assertThat(context.getMessages()).extracting(LlmMessage::content)
                .doesNotContain("旧问题事实", "旧问题结论")
                .contains("当前问题历史"))
            .verifyComplete();
    }

    /** 1、创建持久化运行；2、关联当前用户和助手消息。 */
    private TaskStartResult taskStartResult() {
        AgentTaskEntity task = new AgentTaskEntity();
        task.setId("task");
        task.setConversationId("conversation");
        task.setTenantId("tenant");
        task.setUserId("user");
        task.setUserMessageId(10L);
        task.setAssistantMessageId(11L);
        task.setSystemPromptContent("系统约束");
        ConversationMessageEntity user = new ConversationMessageEntity();
        user.setId(10L);
        user.setContent("当前问题");
        return new TaskStartResult(task, null, user, new ConversationMessageEntity(), false);
    }

    /** 1、创建 Redis 缓存消息；2、保留上下文使用标记和状态。 */
    private ConversationCacheMessage cacheMessage(Long id, long sequence, String role,
        String status, String content, boolean eligible) {
        return new ConversationCacheMessage(id, sequence, "old-task", null, role, status, content, eligible);
    }

    /** 构造带问题归属的缓存消息，验证多问题会话的上下文隔离。 */
    private ConversationCacheMessage cacheMessage(Long id, long sequence, String taskId, String problemId,
        String role, String status, String content, boolean eligible) {
        return new ConversationCacheMessage(id, sequence, taskId, problemId, null, role, status, content, eligible);
    }

    /** 1、构造数据库历史消息；2、保留缓存重建所需的状态字段。 */
    private ConversationMessageEntity databaseMessage(long sequence, String role, String content,
        boolean includedInContext, String status) {
        ConversationMessageEntity message = new ConversationMessageEntity();
        message.setSequenceNo(sequence);
        message.setRole(role);
        message.setContent(content);
        message.setIncludedInContext(includedInContext);
        message.setStatus(status);
        return message;
    }
}
