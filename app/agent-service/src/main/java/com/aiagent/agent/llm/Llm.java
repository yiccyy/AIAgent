package com.aiagent.agent.llm;

import com.aiagent.agent.llm.model.LlmChunk;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;
import com.aiagent.agent.llm.model.ModelCallScope;

import java.util.List;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Agent 使用的模型能力边界。
 *
 * <p>核心流程只依赖这个接口，不依赖 Spring AI 或任何模型供应商的请求、响应类型。</p>
 */
public interface Llm {

    /** 流式生成一轮模型响应，适配器负责把供应商协议归一化为项目模型事件。 */
    Flux<LlmChunk> stream(String taskId, int modelRequestNumber, LlmRequest request);

    /** 生成会话摘要，摘要和 Agent 主循环使用同一个稳定模型边界。 */
    Mono<String> generateSummaryReactive(List<LlmMessage> messages);

    /** 同步生成会话摘要，供同步任务上下文构建流程调用。 */
    String generateSummary(List<LlmMessage> messages);

    /** 带显式来源的摘要边界，辅助调用不借用主循环轮次。 */
    default String generateSummary(List<LlmMessage> messages, ModelCallScope scope) {
        return generateSummary(messages);
    }

    /** 响应式来源在调用时捕获，不能依赖执行线程继承请求身份。 */
    default Mono<String> generateSummaryReactive(List<LlmMessage> messages, ModelCallScope scope) {
        return generateSummaryReactive(messages);
    }

    /** 检查当前应用的模型能力是否已经装配。 */
    void checkConfigured();
}
