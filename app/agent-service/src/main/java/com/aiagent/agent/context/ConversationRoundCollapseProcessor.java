package com.aiagent.agent.context;

import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/** 按模型轮次折叠历史消息，保证助手工具调用和工具结果不会被拆开。 */
@Component
public class ConversationRoundCollapseProcessor {

    private static final int DEFAULT_RETAINED_ROUNDS = 4;
    private static final String COLLAPSED_CONTENT = "[历史轮次已折叠，证据可按事件读取]";

    /**
     * 折叠较早模型轮次，保留最近四轮完整消息。
     *
     * <p>执行步骤：1、保留系统和首个用户消息；2、按助手消息切分模型轮次，
     * 将其后的工具消息归入同一轮；3、只替换较早轮次的助手正文；
     * 4、保留工具调用骨架和结果引用。
     * 这样既能释放重复的模型文本，又不会形成孤立的工具结果。</p>
     */
    public LlmRequest collapse(LlmRequest request) {
        return collapse(request, DEFAULT_RETAINED_ROUNDS);
    }

    /** 按指定的最近轮次数生成新的请求视图，不修改原始请求。 */
    public LlmRequest collapse(LlmRequest request, int retainedRounds) {
        List<LlmMessage> messages = request.messages();
        List<RoundRange> rounds = findRounds(messages);
        if (rounds.size() <= retainedRounds) {
            return request;
        }
        int collapseCount = rounds.size() - Math.max(1, retainedRounds);
        List<LlmMessage> requestMessages = new ArrayList<>(messages);
        for (int index = 0; index < collapseCount; index++) {
            RoundRange range = rounds.get(index);
            LlmMessage assistant = messages.get(range.start());
            requestMessages.set(range.start(), LlmMessage.assistant(COLLAPSED_CONTENT, assistant.toolCalls()));
        }
        return new LlmRequest(requestMessages, request.tools(), request.thinkingMode());
    }

    /** 找到所有助手轮次，工具结果天然归属于前一个助手轮次。 */
    private List<RoundRange> findRounds(List<LlmMessage> messages) {
        List<RoundRange> rounds = new ArrayList<>();
        int start = -1;
        for (int index = 0; index < messages.size(); index++) {
            if (messages.get(index).role() != LlmMessage.Role.ASSISTANT) {
                continue;
            }
            if (start >= 0) {
                rounds.add(new RoundRange(start, index));
            }
            start = index;
        }
        if (start >= 0) {
            rounds.add(new RoundRange(start, messages.size()));
        }
        return List.copyOf(rounds);
    }

    /** 不可变的轮次范围，右边界为排他位置。 */
    private static final class RoundRange {

        private final int start;
        private final int end;

        private RoundRange(int start, int end) {
            this.start = start;
            this.end = end;
        }

        private int start() {
            return start;
        }

        private int end() {
            return end;
        }
    }
}
