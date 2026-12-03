package com.aiagent.agent.config.properties;

import com.aiagent.agent.config.properties.AppProperties.AgentLoopProperties;
import com.aiagent.agent.conversation.enums.ConversationMode;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** 验证 Agent 主循环按模式选择预算，并拒绝无法保留最终回答时间的配置。 */
class AgentLoopPropertiesTests {

    @Test
    void shouldReturnBudgetByConversationMode() {
        // 1、读取默认配置；2、分别按答疑和排查模式取值；3、验证预算互不混用。
        AgentLoopProperties properties = new AgentLoopProperties();

        assertThat(properties.getMaxModelRounds(ConversationMode.KNOWLEDGE)).isEqualTo(4);
        assertThat(properties.getMaxModelRounds(ConversationMode.PROBLEM)).isEqualTo(10);
        assertThat(properties.getMaxModelDuration(ConversationMode.KNOWLEDGE)).isEqualTo(Duration.ofSeconds(60));
        assertThat(properties.getFinalAnswerReserve(ConversationMode.PROBLEM)).isEqualTo(Duration.ofSeconds(20));
    }

    @Test
    void shouldRejectFinalAnswerReserveNotLessThanMaximumDuration() {
        // 1、让排查最终回答预留等于总预算；2、执行组合校验；3、确认配置被拒绝。
        AgentLoopProperties properties = new AgentLoopProperties();
        properties.setProblemMaxModelDuration(Duration.ofSeconds(20));
        properties.setProblemFinalAnswerReserve(Duration.ofSeconds(20));

        assertThat(properties.isModelDurationBudgetValid()).isFalse();
    }
}
