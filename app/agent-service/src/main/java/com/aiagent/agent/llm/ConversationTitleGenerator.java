package com.aiagent.agent.llm;

import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.ModelCallScope;
import java.util.List;
import reactor.core.publisher.Mono;

/**
 * 会话标题生成能力边界。
 *
 * <p>为什么单独定义：标题属于低成本辅助能力，
 * 不应让主循环模型接口感知具体小模型或供应商。</p>
 */
public interface ConversationTitleGenerator {

    /** 1、接收已经裁剪的标题上下文；2、限制输出 Token；3、异步返回原始标题。 */
    Mono<String> generateTitleReactive(List<LlmMessage> messages, int maxOutputTokens);

    /** 标题调用带会话来源，便于独立记录用量，非 Spring 实现可沿用原能力。 */
    default Mono<String> generateTitleReactive(List<LlmMessage> messages, int maxOutputTokens, ModelCallScope scope) {
        return generateTitleReactive(messages, maxOutputTokens);
    }
}
