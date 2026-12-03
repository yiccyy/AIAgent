package com.aiagent.agent.context;

import com.aiagent.agent.config.properties.AppProperties.ConversationProperties;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;

import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 根据请求预算和消息结构选择上下文压缩阶段，不负责修改消息。 */
@Component
@RequiredArgsConstructor
public class ContextCompressionPlanner {

    private final ContextTokenEstimator tokenEstimator;
    private final ConversationProperties conversationProperties;

    /**
     * 生成一次请求的压缩计划。
     *
     * <p>执行步骤：1、估算完整请求；2、请求未超限时直接返回空计划；
     * 3、优先选择历史工具结果老化；4、没有可老化内容时交给后续策略处理。
     * 这样可以保证低成本策略先执行，并为后续工具交互移除保留可校验摘要。</p>
     */
    public ContextCompressionPlan plan(LlmRequest request) {
        int estimatedTokens = tokenEstimator.estimateRequestTokens(request);
        if (estimatedTokens <= conversationProperties.getMaxContextTokens()) {
            return new ContextCompressionPlan(estimatedTokens,
                conversationProperties.getMaxContextTokens(), List.of());
        }
        List<ContextCompressionStage> stages = new ArrayList<>();
        if (containsToolResult(request)) {
            stages.add(ContextCompressionStage.TOOL_RESULT_AGING);
        }
        stages.add(ContextCompressionStage.TOOL_INTERACTION_COLLAPSE);
        stages.add(ContextCompressionStage.FULL_SUMMARY);
        return new ContextCompressionPlan(estimatedTokens,
            conversationProperties.getMaxContextTokens(), stages);
    }

    /** 判断请求是否已经满足配置预算，供管理器在各压缩阶段之间复用。 */
    public boolean fits(LlmRequest request) {
        return tokenEstimator.estimateRequestTokens(request) <= conversationProperties.getMaxContextTokens();
    }

    /** 判断请求中是否存在可以先行老化的工具结果。 */
    private boolean containsToolResult(LlmRequest request) {
        return request.messages().stream()
            .anyMatch(message -> message.role() == LlmMessage.Role.TOOL && !message.toolResults().isEmpty());
    }
}
