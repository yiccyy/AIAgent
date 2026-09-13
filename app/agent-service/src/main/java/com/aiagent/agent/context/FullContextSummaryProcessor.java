package com.aiagent.agent.context;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.llm.Llm;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/** 在轮次折叠仍不足时生成结构化排障摘要，并保留最近轮次继续推理。 */
@Component
public class FullContextSummaryProcessor {

    private static final int RETAINED_ROUNDS = 2;
    private static final int MAX_SUMMARY_INPUT_TOKENS = 12000;
    private static final String SUMMARY_PREFIX = "历史会话摘要，仅描述用户与助手交流内容：\n";
    private static final String SUMMARY_PROMPT = """
        你负责压缩用户与助手的历史会话，不负责总结工具结果和证据。
        只输出简洁中文，不得补充原文不存在的事实，不得输出隐藏思维过程。
        必须严格使用以下格式：
        【用户问题】用户希望解决的问题。
        【用户提供的信息】用户明确给出的事实、背景和补充条件。
        【已经达成的共识】用户与助手已经确认的处理方向和决定。
        【会话约束与待确认】必须遵守的限制，以及仍需用户确认的信息。
        """;

    private final Llm llm;
    private final ContextTokenEstimator tokenEstimator;

    public FullContextSummaryProcessor(Llm llm, ContextTokenEstimator tokenEstimator) {
        this.llm = llm;
        this.tokenEstimator = tokenEstimator;
    }

    /** 创建未配置摘要模型的处理器，供独立测试和兼容入口安全失败。 */
    public static FullContextSummaryProcessor unavailable(ContextTokenEstimator tokenEstimator) {
        return new FullContextSummaryProcessor(null, tokenEstimator);
    }

    /**
     * 生成新的请求视图，摘要失败时拒绝请求而不是静默丢弃历史。
     *
     * <p>执行步骤：1、从请求中提取较早的用户和助手正文；2、限制摘要请求输入大小；
     * 3、调用无工具摘要模型；4、拼接摘要和最近轮次；5、返回全新的模型请求。</p>
     */
    public LlmRequest summarize(LlmRequest request) {
        List<LlmMessage> messages = request.messages();
        int recentStart = recentStart(messages, RETAINED_ROUNDS);
        List<LlmMessage> oldMessages = messages.subList(0, recentStart).stream()
            .filter(this::isDialogueMessage).toList();
        if (oldMessages.isEmpty()) {
            throw AgentException.conflict("历史上下文无法继续压缩，请缩小排障范围或新建会话");
        }
        if (llm == null) {
            throw AgentException.conflict("历史摘要模型未配置，暂时无法继续模型调用");
        }
        String input = renderForSummary(limitSummaryInput(oldMessages));
        String summary;
        try {
            summary = llm.generateSummary(List.of(LlmMessage.system(SUMMARY_PROMPT), LlmMessage.user(input)));
        } catch (RuntimeException exception) {
            throw AgentException.conflict("历史上下文摘要失败，暂时无法继续模型调用");
        }
        if (summary == null || summary.isBlank()) {
            throw AgentException.conflict("历史上下文摘要为空，暂时无法继续模型调用");
        }
        List<LlmMessage> requestMessages = new ArrayList<>();
        messages.stream().limit(recentStart)
            .filter(message -> message.role() == LlmMessage.Role.SYSTEM)
            .forEach(requestMessages::add);
        requestMessages.add(LlmMessage.system(SUMMARY_PREFIX + summary));
        requestMessages.addAll(messages.subList(recentStart, messages.size()));
        return new LlmRequest(requestMessages, request.tools(), request.thinkingMode());
    }

    /** 从尾部保留指定数量的助手模型轮次，工具结果属于其前一个轮次。 */
    private int recentStart(List<LlmMessage> messages, int retainedRounds) {
        List<Integer> starts = new ArrayList<>();
        for (int index = 0; index < messages.size(); index++) {
            if (messages.get(index).role() == LlmMessage.Role.ASSISTANT) {
                starts.add(index);
            }
        }
        if (starts.size() <= retainedRounds) {
            return starts.isEmpty() ? Math.max(0, messages.size() - 1) : starts.get(0);
        }
        return starts.get(starts.size() - retainedRounds);
    }

    /** 在摘要调用前限制输入，优先保留首尾两端以同时覆盖早期证据和最新状态。 */
    private List<LlmMessage> limitSummaryInput(List<LlmMessage> messages) {
        int totalTokens = messages.stream().mapToInt(this::estimateMessageTokens).sum();
        if (totalTokens <= MAX_SUMMARY_INPUT_TOKENS) {
            return messages;
        }
        List<LlmMessage> limited = new ArrayList<>();
        int headTokens = 0;
        for (LlmMessage message : messages) {
            int tokens = estimateMessageTokens(message);
            if (headTokens + tokens > MAX_SUMMARY_INPUT_TOKENS / 2) {
                break;
            }
            limited.add(message);
            headTokens += tokens;
        }
        List<LlmMessage> tail = new ArrayList<>();
        int tailTokens = 0;
        for (int index = messages.size() - 1; index >= 0; index--) {
            LlmMessage message = messages.get(index);
            int tokens = estimateMessageTokens(message);
            if (tailTokens + tokens > MAX_SUMMARY_INPUT_TOKENS / 2) {
                break;
            }
            tail.add(0, message);
            tailTokens += tokens;
        }
        limited.add(LlmMessage.system("[摘要输入中间部分已省略，完整事件仍可回读]"));
        limited.addAll(tail);
        return List.copyOf(limited);
    }

    /** 把用户和助手正文转换为摘要模型可理解的文本，工具进度由独立摘要负责。 */
    private String renderForSummary(List<LlmMessage> messages) {
        StringBuilder content = new StringBuilder("需要压缩的历史会话：\n");
        for (LlmMessage message : messages) {
            content.append(message.role()).append(": ").append(message.content()).append('\n');
        }
        return content.toString();
    }

    /** 使用与请求预算相同的估算方法限制摘要输入。 */
    private int estimateMessageTokens(LlmMessage message) {
        int tokens = tokenEstimator.estimateTokens(message.content());
        tokens += message.toolCalls().stream().mapToInt(call -> tokenEstimator.estimateTokens(call.arguments())).sum();
        tokens += message.toolResults().stream()
            .mapToInt(result -> tokenEstimator.estimateTokens(result.content())).sum();
        return tokens;
    }

    /** 会话摘要只处理用户和助手正文，工具排障进度由 tool_summary 单独维护。 */
    private boolean isDialogueMessage(LlmMessage message) {
        return message.role() == LlmMessage.Role.USER || message.role() == LlmMessage.Role.ASSISTANT;
    }
}
