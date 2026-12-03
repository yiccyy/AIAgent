package com.aiagent.agent.conversation.service;

import com.aiagent.agent.config.properties.AppProperties.ConversationProperties;
import com.aiagent.agent.llm.Llm;
import com.aiagent.agent.llm.model.ModelCallScope;
import com.aiagent.agent.context.ContextTokenEstimator;
import com.aiagent.agent.conversation.entity.ConversationMessageEntity;
import com.aiagent.agent.conversation.entity.ConversationSummaryEntity;
import com.aiagent.agent.conversation.enums.MessageRole;
import com.aiagent.agent.conversation.model.ConversationSummaryResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;

/**
 * 验证摘要覆盖边界和最近轮次保留规则。
 */
class ConversationSummaryServiceTests {

    @Test
    void shouldExtendPreviousBoundaryAndKeepLatestRoundVerbatim() {
        // 1、准备已有摘要和三轮消息；2、继续总结中间轮次；3、保留最后一轮原文。
        Llm chatModelClient = mock(Llm.class);
        ConversationSummaryPersistenceService summaryPersistenceService =
            mock(ConversationSummaryPersistenceService.class);
        ConversationProperties properties = new ConversationProperties();
        properties.setRecentMessageRounds(1);
        properties.setMaxContextTokens(1024);
        ConversationSummaryEntity saved = summary("新摘要", 4);
        when(chatModelClient.generateSummaryReactive(anyList(), any(ModelCallScope.class)))
            .thenReturn(Mono.just("新摘要"));
        when(summaryPersistenceService.saveSummaryReactive(anyString(), anyString(), anyLong(), anyInt()))
            .thenReturn(Mono.just(saved));
        ConversationSummaryService service = new ConversationSummaryService(chatModelClient,
            summaryPersistenceService, properties, new ContextTokenEstimator());

        ConversationSummaryResult result = service.summarizeForContextReactive("conversation-a", messages(),
            summary("旧摘要", 2), "系统提示词", "当前问题").block();

        assertThat(result.lastSummarizedSequence()).isEqualTo(4);
        assertThat(result.summary()).isEqualTo("新摘要");
        assertThat(result.recentMessages()).extracting(ConversationMessageEntity::getSequenceNo)
            .containsExactly(5L, 6L);
        verify(summaryPersistenceService).saveSummaryReactive("conversation-a", "新摘要", 4, 2);
        // 摘要来源按会话显式传递，执行线程不依赖请求身份的隐式继承。
        ArgumentCaptor<ModelCallScope> scope = ArgumentCaptor.forClass(ModelCallScope.class);
        verify(chatModelClient).generateSummaryReactive(anyList(), scope.capture());
        assertThat(scope.getValue().getConversationId()).isEqualTo("conversation-a");
        assertThat(scope.getValue().getPurpose()).isEqualTo("CONTEXT_SUMMARY");
    }

    /** 1、创建三轮成功消息；2、按会话顺序返回。 */
    private List<ConversationMessageEntity> messages() {
        return List.of(message(1, MessageRole.USER), message(2, MessageRole.ASSISTANT),
            message(3, MessageRole.USER), message(4, MessageRole.ASSISTANT),
            message(5, MessageRole.USER), message(6, MessageRole.ASSISTANT));
    }

    /** 1、写入角色和序号；2、标记为可进入上下文的完成消息。 */
    private ConversationMessageEntity message(long sequence, MessageRole role) {
        ConversationMessageEntity message = new ConversationMessageEntity();
        message.setConversationId("conversation-a");
        message.setSequenceNo(sequence);
        message.setRole(role.name());
        message.setStatus("COMPLETED");
        message.setContent("消息-" + sequence);
        message.setIncludedInContext(true);
        return message;
    }

    /** 1、创建摘要内容；2、设置已覆盖消息边界。 */
    private ConversationSummaryEntity summary(String content, long boundary) {
        ConversationSummaryEntity summary = new ConversationSummaryEntity();
        summary.setContent(content);
        summary.setLastSummarizedSequence(boundary);
        return summary;
    }
}
