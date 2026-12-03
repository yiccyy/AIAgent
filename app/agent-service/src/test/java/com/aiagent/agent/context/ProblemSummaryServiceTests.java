package com.aiagent.agent.context;

import com.aiagent.agent.conversation.cache.ProblemContextData;
import com.aiagent.agent.conversation.entity.ConversationEventEntity;
import com.aiagent.agent.conversation.entity.ConversationMessageEntity;
import com.aiagent.agent.conversation.entity.ConversationSummaryEntity;
import com.aiagent.agent.conversation.entity.ProblemContextEntity;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.conversation.repository.ProblemContextMapper;
import com.aiagent.agent.conversation.service.ToolSummaryCodec;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolResult;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** 验证旧摘要与完整工具交互衔接，不因备用读取而丢掉未覆盖内容。 */
class ProblemSummaryServiceTests {
    private final ObjectMapper json = new ObjectMapper();
    private final ProblemContextCodec codec = new ProblemContextCodec(json);
    private final ProblemContextMapper mapper = mock(ProblemContextMapper.class);
    private final ConversationMapper conversations = mock(ConversationMapper.class);
    private final ProblemSummaryService service = new ProblemSummaryService(mapper, conversations,
        new ToolSummaryCodec(json), codec, new ProblemHistoryBuilder(), json);

    @Test
    void shouldRemoveCoveredToolGroupAndKeepUncoveredGroupWithNullCallContent() {
        // 同一任务有两组工具，只有第一组已进入摘要，第二组必须完整保留。
        ConversationSummaryEntity summary = summary();
        when(conversations.findLatestSummary("conversation")).thenReturn(summary);
        List<ConversationEventEntity> events = List.of(
            event(1, "ASSISTANT_MESSAGE", "原始检查说明", null, 1),
            event(2, "TOOL_CALL", null, "a", 1), event(3, "TOOL_RESULT", "SUCCESS", "a", 1),
            event(4, "ASSISTANT_MESSAGE", "未覆盖的检查说明", null, 2),
            event(5, "TOOL_CALL", null, "b", 2), event(6, "TOOL_RESULT", "UNKNOWN", "b", 2),
            event(7, "USER_MESSAGE", "当前输入", null, 3));
        List<LlmMessage> restored = codec.decode(service.restore(data(events)).getContext().getHistoryJson());
        assertThat(restored).flatExtracting(LlmMessage::toolCalls).extracting(ToolCall::id).containsExactly("b");
        assertThat(restored).flatExtracting(LlmMessage::toolResults).extracting(ToolResult::content)
            .containsExactly("UNKNOWN");
        assertThat(restored).extracting(LlmMessage::content)
            .contains("原始检查说明", "未覆盖的检查说明", "当前输入");
    }

    @Test
    void shouldKeepWholeBatchWhenOnlyOneOfTwoParallelCallsIsSummarized() {
        when(conversations.findLatestSummary("conversation")).thenReturn(summary());
        List<ConversationEventEntity> events = List.of(event(1, "ASSISTANT_MESSAGE", "并发检查", null, 1),
            event(2, "TOOL_CALL", null, "a", 1), event(3, "TOOL_CALL", null, "b", 1),
            event(4, "TOOL_RESULT", "FAILED", "b", 1), event(5, "TOOL_RESULT", "SUCCESS", "a", 1));
        List<LlmMessage> restored = codec.decode(service.restore(data(events)).getContext().getHistoryJson());
        assertThat(restored).flatExtracting(LlmMessage::toolCalls).extracting(ToolCall::id).containsExactly("a", "b");
        assertThat(restored).flatExtracting(LlmMessage::toolResults).extracting(ToolResult::content)
            .containsExactly("FAILED", "SUCCESS");
    }

    @Test
    void shouldKeepCallStructureWhenAssistantBodyWasAlreadySummarized() {
        ConversationSummaryEntity summary = summary();
        summary.setToolSummary("");
        summary.setContent("已有对话摘要");
        summary.setLastSummarizedSequence(10);
        when(mapper.findReusableSummary("conversation", "problem", 3)).thenReturn(summary);
        ConversationMessageEntity body = new ConversationMessageEntity();
        body.setTaskId("task");
        body.setRole("ASSISTANT");
        body.setContent("已摘要的正文");
        when(mapper.listSummarizedMessages("conversation", "problem", 10)).thenReturn(List.of(body));
        List<ConversationEventEntity> events = List.of(event(1, "ASSISTANT_MESSAGE", body.getContent(), null, 1),
            event(2, "TOOL_CALL", null, "a", 1), event(3, "TOOL_RESULT", "SUCCESS", "a", 1));
        List<LlmMessage> restored = codec.decode(service.restore(data(events)).getContext().getHistoryJson());
        assertThat(restored).extracting(LlmMessage::content).doesNotContain(body.getContent());
        assertThat(restored).flatExtracting(LlmMessage::toolCalls).extracting(ToolCall::id).containsExactly("a");
        assertThat(restored).flatExtracting(LlmMessage::toolResults).hasSize(1);
    }

    /** 构造当前问题已有工具摘要，只覆盖调用 a。 */
    private ConversationSummaryEntity summary() {
        ConversationSummaryEntity summary = new ConversationSummaryEntity();
        summary.setId(1L);
        summary.setToolSummary("{\"problemId\":\"problem\",\"completedChecks\":[{\"groupKey\":\"check\","
            + "\"text\":\"已经完成检查\",\"toolCallIds\":[\"a\"]}]}");
        return summary;
    }

    /** 保留数据库原始事件顺序，工具调用事件允许正文为空。 */
    private ConversationEventEntity event(long sequence, String type, String content, String callId, int round) {
        ConversationEventEntity event = new ConversationEventEntity();
        event.setSequenceNo(sequence);
        event.setEventType(type);
        event.setTaskId("task");
        event.setModelRound(round);
        event.setContent(content);
        event.setToolCallId(callId);
        event.setToolName("query");
        return event;
    }

    /** 没有完整压缩记录时，以两类摘要作为备用来源。 */
    private ProblemContextData data(List<ConversationEventEntity> events) {
        ProblemContextEntity context = new ProblemContextEntity();
        context.setConversationId("conversation");
        context.setProblemId("problem");
        return new ProblemContextData(context, events, events.get(events.size() - 1).getSequenceNo());
    }
}
