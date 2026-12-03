package com.aiagent.agent.context;

import com.aiagent.agent.conversation.entity.ConversationEventEntity;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;

/** 按真实模型轮次恢复问题历史，不把同一轮的多个调用拆成多轮。 */
@Component
public class ProblemHistoryBuilder {
    /** 1、保留用户原文；2、合并助手正文和同轮调用；3、按事件顺序补齐工具结果。 */
    public List<LlmMessage> build(List<ConversationEventEntity> events) {
        List<LlmMessage> messages = new ArrayList<>();
        for (int index = 0; index < events.size(); index++) {
            ConversationEventEntity event = events.get(index);
            if ("USER_MESSAGE".equals(event.getEventType())) {
                messages.add(LlmMessage.user(event.getContent()));
            } else if ("ASSISTANT_MESSAGE".equals(event.getEventType())) {
                List<ToolCall> calls = new ArrayList<>();
                while (index + 1 < events.size() && isSameRoundCall(event, events.get(index + 1))) {
                    calls.add(toCall(events.get(++index)));
                }
                messages.add(LlmMessage.assistant(event.getContent(), calls));
            } else if ("TOOL_CALL".equals(event.getEventType())) {
                List<ToolCall> calls = new ArrayList<>();
                calls.add(toCall(event));
                while (index + 1 < events.size() && isSameRoundCall(event, events.get(index + 1))) {
                    calls.add(toCall(events.get(++index)));
                }
                messages.add(LlmMessage.assistant("", calls));
            } else if ("TOOL_RESULT".equals(event.getEventType())) {
                messages.add(LlmMessage.tool(List.of(new ToolResult(event.getToolCallId(), event.getToolName(),
                    event.getContent(), event.getSnapshotKey()))));
            } else {
                throw new IllegalArgumentException("不支持的历史事件类型：" + event.getEventType());
            }
        }
        return List.copyOf(messages);
    }

    /** 同任务同轮的调用才允许合并，旧数据缺少轮次时依然保留相邻调用。 */
    private boolean isSameRoundCall(ConversationEventEntity first, ConversationEventEntity next) {
        return "TOOL_CALL".equals(next.getEventType()) && Objects.equals(first.getTaskId(), next.getTaskId())
            && Objects.equals(first.getModelRound(), next.getModelRound());
    }

    /** 转换工具调用，原始参数保持不变。 */
    private ToolCall toCall(ConversationEventEntity event) {
        return new ToolCall(event.getToolCallId(), "function", event.getToolName(), event.getToolArgumentsJson());
    }
}
