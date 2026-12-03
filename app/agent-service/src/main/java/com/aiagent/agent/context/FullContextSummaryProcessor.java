package com.aiagent.agent.context;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.llm.Llm;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;
import com.aiagent.agent.llm.model.ModelCallScope;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/** 在旧工具交互移除后仍不足时生成会话摘要，并保留最近轮次继续推理。 */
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
     * 合并旧摘要和新增正文，原始事件保持不变。
     * 步骤：1、选择旧对话；2、顺序分批合并全部正文；3、替换旧摘要；
     * 4、保留未折叠的工具交互和最近轮次。
     */
    public LlmRequest summarize(LlmRequest request) {
        return summarize(request, null);
    }

    /** 保留独立使用入口，同时为真实任务显式携带摘要调用来源。 */
    public LlmRequest summarize(LlmRequest request, ModelCallScope scope) {
        List<LlmMessage> messages = request.messages();
        int recentStart = recentStart(messages, RETAINED_ROUNDS);
        List<LlmMessage> oldMessages = messages.subList(0, recentStart).stream()
            .filter(this::isDialogueMessage).toList();
        if (oldMessages.isEmpty() || llm == null) {
            throw AgentException.conflict("历史上下文无法继续压缩，或摘要模型未配置");
        }
        String previous = messages.stream().filter(this::isSummary)
            .map(message -> message.content().substring(SUMMARY_PREFIX.length()))
            .collect(java.util.stream.Collectors.joining("\n"));
        String summary = summarizeAll(previous, renderForSummary(oldMessages), scope);
        List<LlmMessage> result = new ArrayList<>();
        for (int index = 0; index < messages.size(); index++) {
            LlmMessage message = messages.get(index);
            if (isSummary(message) || index < recentStart && isDialogueMessage(message)) {
                continue;
            }
            result.add(message);
        }
        int summaryIndex = !result.isEmpty() && result.get(0).role() == LlmMessage.Role.SYSTEM ? 1 : 0;
        result.add(summaryIndex, LlmMessage.system(SUMMARY_PREFIX + summary));
        return new LlmRequest(result, request.tools(), request.thinkingMode());
    }

    /** 顺序消费全部正文，单条超长消息也分段处理，禁止省略中间内容。 */
    private String summarizeAll(String previous, String text, ModelCallScope scope) {
        int offset = 0;
        String summary = previous;
        while (offset < text.length()) {
            String prefix = "已有会话摘要：\n" + summary + "\n本批新增正文：\n";
            int available = MAX_SUMMARY_INPUT_TOKENS - tokenEstimator.estimateTokens(SUMMARY_PROMPT)
                - tokenEstimator.estimateTokens(prefix) - 128;
            if (available <= 0) {
                throw AgentException.conflict("已有摘要超过摘要输入预算，未覆盖原始历史");
            }
            int remaining = text.codePointCount(offset, text.length());
            int end = text.offsetByCodePoints(offset, Math.min(remaining, available * 2));
            summary = requestSummary(prefix + text.substring(offset, end), scope);
            offset = end;
        }
        return summary;
    }

    /** 摘要调用失败或返回空内容时停止，不发布不完整的压缩历史。 */
    private String requestSummary(String input, ModelCallScope scope) {
        String summary;
        try {
            List<LlmMessage> messages = List.of(LlmMessage.system(SUMMARY_PROMPT), LlmMessage.user(input));
            summary = scope == null ? llm.generateSummary(messages) : llm.generateSummary(messages, scope);
        } catch (RuntimeException exception) {
            throw AgentException.conflict("历史上下文摘要失败，暂时无法继续模型调用");
        }
        if (summary == null || summary.isBlank()) {
            throw AgentException.conflict("历史上下文摘要为空，暂时无法继续模型调用");
        }
        return summary;
    }

    /** 只识别系统角色的会话摘要，避免误删正文中出现相同文字的用户消息。 */
    private boolean isSummary(LlmMessage message) {
        return message.role() == LlmMessage.Role.SYSTEM && message.content().startsWith(SUMMARY_PREFIX);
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

    /** 把用户和助手正文转换为摘要模型可理解的文本，工具进度由独立摘要负责。 */
    private String renderForSummary(List<LlmMessage> messages) {
        StringBuilder content = new StringBuilder("需要压缩的历史会话：\n");
        for (LlmMessage message : messages) {
            content.append(message.role()).append(": ").append(message.content()).append('\n');
        }
        return content.toString();
    }

    /** 会话摘要只处理用户和助手正文，工具排障进度由 tool_summary 单独维护。 */
    private boolean isDialogueMessage(LlmMessage message) {
        return message.role() == LlmMessage.Role.USER
            || message.role() == LlmMessage.Role.ASSISTANT && message.toolCalls().isEmpty();
    }
}
