package com.aiagent.agent.conversation.service;

import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.properties.AppProperties.AgentPromptProperties;
import com.aiagent.agent.llm.ConversationTitleGenerator;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.ModelCallScope;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 验证语义标题的 Token 约束、结果清理和失败隔离。 */
class ConversationTitleServiceTests {

    private final ConversationTitleGenerator titleGenerator = mock(ConversationTitleGenerator.class);
    private final ConversationManagementService managementService = mock(ConversationManagementService.class);
    private final AgentPromptProperties properties = new AgentPromptProperties();
    private final UserRequestContext userContext = new UserRequestContext("tenant", "user");
    private ConversationTitleService titleService;

    @BeforeEach
    void setUp() {
        properties.setTitleSystemPrompt("只输出短标题");
        properties.setTitleMaxInputCodePoints(10);
        properties.setTitleMaxOutputTokens(24);
        properties.setTitleMaxCodePoints(8);
        titleService = new ConversationTitleService(titleGenerator, managementService, properties);
    }

    @Test
    void shouldUseSeparatePromptAndStrictLengthLimits() {
        // 1、限制输入；2、清理模型包装；3、限制最终标题并安全落库。
        when(titleGenerator.generateTitleReactive(anyList(), eq(24), any(ModelCallScope.class)))
            .thenReturn(Mono.just("标题：数据库连接池耗尽问题。"));
        when(managementService.updateGeneratedTitleReactive(userContext, "conversation-1", "数据库连接池耗尽"))
            .thenReturn(Mono.just(true));

        Boolean changed = titleService.generateTitleReactive(userContext, "conversation-1",
            "  排查数据库连接池耗尽以及接口超时  ").block();

        ArgumentCaptor<List<LlmMessage>> captor = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<ModelCallScope> scope = ArgumentCaptor.forClass(ModelCallScope.class);
        verify(titleGenerator).generateTitleReactive(captor.capture(), eq(24), scope.capture());
        // 标题必须继承可信身份和会话来源，不能错误占用主循环轮次。
        assertThat(scope.getValue().getTenantId()).isEqualTo("tenant");
        assertThat(scope.getValue().getConversationId()).isEqualTo("conversation-1");
        assertThat(scope.getValue().getPurpose()).isEqualTo("CONVERSATION_TITLE");
        assertThat(scope.getValue().getTaskId()).isNull();
        assertThat(captor.getValue()).extracting(LlmMessage::content)
            .containsExactly("只输出短标题", "排查数据库连接池耗尽");
        assertThat(changed).isTrue();
    }

    @Test
    void shouldKeepFallbackWhenModelReturnsBlankTitle() {
        when(titleGenerator.generateTitleReactive(anyList(), eq(24), any(ModelCallScope.class)))
            .thenReturn(Mono.just("标题：。。。"));

        assertThatThrownBy(() -> titleService.generateTitleReactive(
            userContext, "conversation-1", "检查服务").block())
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("模型返回了空会话标题");
        verify(managementService, never()).updateGeneratedTitleReactive(
            eq(userContext), eq("conversation-1"), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void shouldLeaveFallbackWhenModelFails() {
        when(titleGenerator.generateTitleReactive(anyList(), eq(24), any(ModelCallScope.class)))
            .thenReturn(Mono.error(new IllegalStateException("模型不可用")));

        assertThatThrownBy(() -> titleService.generateTitleReactive(
            userContext, "conversation-1", "检查服务").block())
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("模型不可用");
        verifyNoInteractions(managementService);
    }
}
