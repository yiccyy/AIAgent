package com.aiagent.agent.context;

import com.aiagent.agent.conversation.cache.ProblemContextData;
import com.aiagent.agent.conversation.entity.ConversationEventEntity;
import com.aiagent.agent.conversation.entity.ConversationMessageEntity;
import com.aiagent.agent.conversation.entity.ConversationSummaryEntity;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.conversation.repository.ProblemContextMapper;
import com.aiagent.agent.conversation.service.ToolSummaryCodec;
import com.aiagent.agent.llm.model.LlmMessage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** 没有完整压缩记录时，继续使用已有对话摘要、工具摘要和未被摘要覆盖的消息。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProblemSummaryService {
    private final ProblemContextMapper mapper;
    private final ConversationMapper conversationMapper;
    private final ToolSummaryCodec toolCodec;
    private final ProblemContextCodec contextCodec;
    private final ProblemHistoryBuilder historyBuilder;
    private final ObjectMapper objectMapper;

    /**
     * 1、读取当前问题可用的两类摘要；2、移除已明确覆盖的原文；
     * 3、保留未覆盖的工具交互和最近消息；4、交给现有问题缓存复用。
     * 此方法不调用摘要模型，也不写入新的压缩记录。
     */
    public ProblemContextData restore(ProblemContextData original) {
        var context = original.getContext();
        ConversationSummaryEntity summary = mapper.findReusableSummary(context.getConversationId(),
            context.getProblemId(), original.getLastSequence());
        ConversationSummaryEntity latest = conversationMapper.findLatestSummary(context.getConversationId());
        String toolSummary = selectToolSummary(latest, summary, context.getProblemId());
        if (summary == null && toolSummary.isBlank()) {
            return original;
        }
        List<ConversationMessageEntity> covered = summary == null ? List.of()
            : mapper.listSummarizedMessages(context.getConversationId(), context.getProblemId(),
                summary.getLastSummarizedSequence());
        List<LlmMessage> history = new ArrayList<>();
        if (summary != null) {
            history.add(LlmMessage.system(ProblemContextCodec.SUMMARY_PREFIX + summary.getContent()));
        }
        String rendered = toolCodec.renderForModel(toolSummary, context.getProblemId());
        if (!rendered.isBlank()) {
            history.add(LlmMessage.system(rendered));
        }
        history.addAll(remainingMessages(original.getEvents(), covered,
            toolCodec.readToolCallIds(toolSummary, context.getProblemId())));
        context.setHistoryJson(contextCodec.encode(history));
        context.setToolSummary(toolSummary);
        context.setCoveredEventSequence(original.getLastSequence());
        log.info("已复用问题短期记忆摘要，problemId={}，textSummary={}，toolSummary={}", context.getProblemId(),
            summary != null, !toolSummary.isBlank());
        return new ProblemContextData(context, List.of(), original.getLastSequence());
    }

    /** 工具摘要按其自身问题编号选择；旧纯文本只在会话摘要归属已经确认时复用。 */
    private String selectToolSummary(ConversationSummaryEntity latest, ConversationSummaryEntity summary,
        String problemId) {
        String selected = scopedToolSummary(latest, summary, problemId);
        return selected.isBlank() ? scopedToolSummary(summary, summary, problemId) : selected;
    }

    /** 不能把其他问题的工具结论或无法确认归属的旧文本带入当前问题。 */
    private String scopedToolSummary(ConversationSummaryEntity candidate, ConversationSummaryEntity verified,
        String problemId) {
        if (candidate == null || candidate.getToolSummary() == null || candidate.getToolSummary().isBlank()) {
            return "";
        }
        String value = candidate.getToolSummary();
        try {
            var root = objectMapper.readTree(value);
            if (root == null || !root.isObject() || !problemId.equals(root.path("problemId").asText())) {
                return "";
            }
        } catch (RuntimeException exception) {
            if (verified == null || !Objects.equals(candidate.getId(), verified.getId())) {
                return "";
            }
        }
        return Objects.requireNonNullElse(toolCodec.selectForProblem(value, problemId), "");
    }

    /** 通过普通消息对应事件删除已摘要正文，助手同时携带调用时仍保留调用结构。 */
    private List<LlmMessage> remainingMessages(List<ConversationEventEntity> events,
        List<ConversationMessageEntity> covered, Set<String> summarizedCalls) {
        Map<String, Set<String>> contents = new HashMap<>();
        for (ConversationMessageEntity message : covered) {
            contents.computeIfAbsent(message.getTaskId() + ":" + message.getRole(), key -> new HashSet<>())
                .add(message.getContent());
        }
        List<ConversationEventEntity> retained = new ArrayList<>();
        for (ConversationEventEntity event : events) {
            String role = switch (event.getEventType()) {
                case "USER_MESSAGE" -> "USER";
                case "ASSISTANT_MESSAGE" -> "ASSISTANT";
                default -> "";
            };
            boolean summarized = !role.isEmpty() && event.getContent() != null
                && contents.getOrDefault(event.getTaskId() + ":" + role, Set.of()).contains(event.getContent());
            if (!summarized) {
                retained.add(event);
            }
        }
        List<LlmMessage> messages = historyBuilder.build(retained);
        return removeCoveredTools(messages, summarizedCalls);
    }

    /** 只移除已被工具摘要覆盖的完整调用组，未覆盖交互原样保留，不丢掉中间消息。 */
    private List<LlmMessage> removeCoveredTools(List<LlmMessage> messages, Set<String> summarizedCalls) {
        Map<String, Integer> counts = new HashMap<>();
        messages.forEach(message -> message.toolCalls().forEach(call -> counts.merge(call.id(), 1, Integer::sum)));
        List<LlmMessage> result = new ArrayList<>();
        for (int index = 0; index < messages.size(); index++) {
            LlmMessage message = messages.get(index);
            Set<String> calls = new HashSet<>();
            message.toolCalls().forEach(call -> calls.add(call.id()));
            int end = index + 1;
            Set<String> returned = new HashSet<>();
            while (end < messages.size() && messages.get(end).role() == LlmMessage.Role.TOOL) {
                messages.get(end++).toolResults().forEach(tool -> returned.add(tool.toolCallId()));
            }
            boolean covered = !calls.isEmpty() && summarizedCalls.containsAll(calls) && calls.equals(returned)
                && calls.stream().allMatch(id -> counts.get(id) == 1);
            if (covered) {
                if (!message.content().isBlank()) {
                    result.add(LlmMessage.assistant(message.content(), List.of()));
                }
                index = end - 1;
            } else {
                result.add(message);
            }
        }
        return List.copyOf(result);
    }
}
