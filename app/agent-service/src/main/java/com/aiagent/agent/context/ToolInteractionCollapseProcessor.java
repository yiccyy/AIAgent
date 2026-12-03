package com.aiagent.agent.context;

import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolResult;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 移除已被可校验摘要覆盖的较早工具交互，保留普通对话和最近轮次。 */
@Component
public class ToolInteractionCollapseProcessor {

    private static final int DEFAULT_RETAINED_ROUNDS = 4;
    private static final String REFERENCE_ONLY_MARKER = "\"resultMode\":\"REFERENCE_ONLY\"";

    /**
     * 成组移除较早且已经进入工具摘要的完整工具交互。
     *
     * <p>执行步骤：1、按助手消息切分模型轮次；2、跳过最近四轮；
     * 3、校验旧轮次的全部工具调用已进入摘要且都有结果；
     * 4、同时移除助手工具调用消息和对应工具结果。
     * 成组删除可以避免孤立的工具结果破坏模型协议；
     * 摘要未覆盖或结果不完整时宁可保留原交互。</p>
     */
    public LlmRequest collapse(LlmRequest request, Set<String> summarizedToolCallIds) {
        return collapse(request, DEFAULT_RETAINED_ROUNDS, summarizedToolCallIds);
    }

    /** 按指定的最近轮次数生成新的请求视图，不修改原始请求。 */
    public LlmRequest collapse(LlmRequest request, int retainedRounds, Set<String> summarizedToolCallIds) {
        List<LlmMessage> messages = request.messages();
        List<RoundRange> rounds = findRounds(messages);
        if (rounds.size() <= retainedRounds || summarizedToolCallIds == null || summarizedToolCallIds.isEmpty()) {
            return request;
        }
        int collapseCount = rounds.size() - Math.max(1, retainedRounds);
        CollapseSelection selection = selectRemovableInteractions(messages,
            rounds.subList(0, collapseCount), summarizedToolCallIds);
        if (selection.assistantIndexes().isEmpty()) {
            return request;
        }
        List<LlmMessage> requestMessages = removeSelectedInteractions(messages, selection);
        return new LlmRequest(requestMessages, request.tools(), request.thinkingMode());
    }

    /** 只选择已被摘要完整覆盖且已收齐工具结果的旧交互。 */
    private CollapseSelection selectRemovableInteractions(List<LlmMessage> messages,
        List<RoundRange> rounds, Set<String> summarizedToolCallIds) {
        Set<Integer> assistantIndexes = new HashSet<>();
        Set<String> toolCallIds = new HashSet<>();
        for (RoundRange range : rounds) {
            Set<String> roundCallIds = removableCallIds(messages, range, summarizedToolCallIds);
            if (!roundCallIds.isEmpty()) {
                assistantIndexes.add(range.start());
                toolCallIds.addAll(roundCallIds);
            }
        }
        return new CollapseSelection(assistantIndexes, toolCallIds);
    }

    /** 单轮多工具调用必须全部已摘要且全部有结果，禁止部分删除。 */
    private Set<String> removableCallIds(List<LlmMessage> messages, RoundRange range,
        Set<String> summarizedToolCallIds) {
        LlmMessage assistant = messages.get(range.start());
        Set<String> callIds = new LinkedHashSet<>();
        for (ToolCall toolCall : assistant.toolCalls()) {
            if (toolCall.id() == null || toolCall.id().isBlank()) {
                return Set.of();
            }
            callIds.add(toolCall.id());
        }
        if (callIds.isEmpty() || !summarizedToolCallIds.containsAll(callIds)) {
            return Set.of();
        }
        return compactedResultCallIds(messages, range).containsAll(callIds) ? Set.copyOf(callIds) : Set.of();
    }

    /** 只收集当前轮次内已经一级压缩的终态工具结果，禁止跳过一级直接删除原文。 */
    private Set<String> compactedResultCallIds(List<LlmMessage> messages, RoundRange range) {
        Set<String> resultIds = new HashSet<>();
        for (int index = range.start() + 1; index < range.end(); index++) {
            messages.get(index).toolResults().stream()
                .filter(result -> result.content().contains(REFERENCE_ONLY_MARKER))
                .map(ToolResult::toolCallId).forEach(resultIds::add);
        }
        return resultIds;
    }

    /** 重建请求消息；工具消息含有其他结果时只移除已选中部分。 */
    private List<LlmMessage> removeSelectedInteractions(List<LlmMessage> messages,
        CollapseSelection selection) {
        List<LlmMessage> retained = new ArrayList<>();
        for (int index = 0; index < messages.size(); index++) {
            LlmMessage message = messages.get(index);
            if (selection.assistantIndexes().contains(index)) {
                // 工具摘要只覆盖工具结果，助手同时给出的正文不能随调用结构一起删除。
                if (!message.content().isBlank()) {
                    retained.add(LlmMessage.assistant(message.content(), List.of()));
                }
                continue;
            }
            if (message.role() != LlmMessage.Role.TOOL) {
                retained.add(message);
                continue;
            }
            List<ToolResult> results = message.toolResults().stream()
                .filter(result -> !selection.toolCallIds().contains(result.toolCallId())).toList();
            if (!results.isEmpty()) {
                retained.add(LlmMessage.tool(results));
            }
        }
        return List.copyOf(retained);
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

    /** 一次折叠选中的助手消息位置和工具调用标识。 */
    private static final class CollapseSelection {

        private final Set<Integer> assistantIndexes;
        private final Set<String> toolCallIds;

        private CollapseSelection(Set<Integer> assistantIndexes, Set<String> toolCallIds) {
            this.assistantIndexes = Set.copyOf(assistantIndexes);
            this.toolCallIds = Set.copyOf(toolCallIds);
        }

        private Set<Integer> assistantIndexes() {
            return assistantIndexes;
        }

        private Set<String> toolCallIds() {
            return toolCallIds;
        }
    }
}
