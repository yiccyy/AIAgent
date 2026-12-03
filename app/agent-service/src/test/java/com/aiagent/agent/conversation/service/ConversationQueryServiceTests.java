package com.aiagent.agent.conversation.service;

import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.conversation.entity.ConversationEntity;
import com.aiagent.agent.conversation.entity.ConversationMessageEntity;
import com.aiagent.agent.conversation.api.ConversationResponse;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.problem.entity.EvidenceEntity;
import com.aiagent.agent.problem.service.EvidencePresentationService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import tools.jackson.databind.ObjectMapper;

/** 验证历史回答中的内部证据编号会在公开消息接口中转换为可读依据。 */
class ConversationQueryServiceTests {

    private ConversationMapper conversationMapper;
    private ConversationQueryService queryService;

    @BeforeEach
    void setUp() {
        conversationMapper = mock(ConversationMapper.class);
        DatabaseOperationExecutor databaseExecutor = mock(DatabaseOperationExecutor.class);
        when(databaseExecutor.executeReactive(any())).thenAnswer(invocation -> {
            Callable<Object> operation = invocation.getArgument(0);
            return Mono.fromCallable(operation);
        });
        when(databaseExecutor.execute(any())).thenAnswer(invocation -> {
            Callable<Object> operation = invocation.getArgument(0);
            return operation.call();
        });
        queryService = new ConversationQueryService(conversationMapper, databaseExecutor,
            new EvidencePresentationService(new ObjectMapper()));
    }

    @Test
    void shouldReplaceLegacyEvidenceNumberWithReadableSummary() {
        ConversationEntity conversation = new ConversationEntity();
        conversation.setId("conversation-1");
        when(conversationMapper.findConversation("conversation-1", "tenant-1", "user-1"))
            .thenReturn(conversation);
        EvidenceEntity evidence = new EvidenceEntity();
        evidence.setId(92L);
        evidence.setSourceType("TRACE");
        evidence.setCreatedAt(Instant.parse("2026-09-06T12:21:40Z"));
        evidence.setEvidenceSummary("{\"description\":\"工具执行成功\",\"result\":{\"code\":0,"
            + "\"coupon_scope\":\"movie\",\"current_content_type\":\"variety\"}}");
        when(conversationMapper.findEvidenceInProblem("task-1", "problem-1", 92L)).thenReturn(evidence);
        ConversationMessageEntity message = new ConversationMessageEntity();
        message.setId(2L);
        message.setRole("ASSISTANT");
        message.setTaskId("task-1");
        message.setProblemId("problem-1");
        message.setContent("- 优惠券不可用 [证据: #92]");
        when(conversationMapper.listMessages("conversation-1", null, 20)).thenReturn(List.of(message));

        StepVerifier.create(queryService.listMessagesReactive(
                new UserRequestContext("tenant-1", "user-1"), "conversation-1", null, 20))
            .assertNext(items -> assertThat(items.get(0).content())
                .contains("依据：链路追踪日志（2026-09-06 12:21:40）")
                .contains("优惠券适用范围=movie")
                .doesNotContain("[证据: #92]"))
            .verifyComplete();
    }

    @Test
    void shouldReadAuthoritativeConversationActivityById() {
        ConversationEntity conversation = new ConversationEntity();
        conversation.setId("conversation-1");
        conversation.setMode("KNOWLEDGE");
        conversation.setActiveTaskId("task-1");
        when(conversationMapper.findConversation("conversation-1", "tenant-1", "user-1"))
            .thenReturn(conversation);

        ConversationResponse response = queryService.getConversation(
            new UserRequestContext("tenant-1", "user-1"), "conversation-1");

        assertThat(response.id()).isEqualTo("conversation-1");
        assertThat(response.activeTaskId()).isEqualTo("task-1");
        assertThat(response.mode()).isEqualTo("KNOWLEDGE");
    }
}
