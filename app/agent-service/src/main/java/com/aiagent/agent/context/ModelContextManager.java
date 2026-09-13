package com.aiagent.agent.context;

import com.aiagent.agent.config.properties.AppProperties.ConversationProperties;
import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.conversation.service.ToolSummaryBuilder;
import com.aiagent.agent.conversation.service.ToolSummaryCodec;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;
import com.aiagent.agent.llm.model.ThinkingMode;
import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.observability.HarnessLog;
import com.aiagent.agent.tool.model.ToolDefinition;

import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** 模型上下文统一入口，负责预算分析、策略选择和请求视图生成。 */
@Component
public class ModelContextManager {

    private final ModelContextBudgetService budgetService;
    private final ContextCompressionPlanner compressionPlanner;
    private final ConversationRoundCollapseProcessor roundCollapseProcessor;
    private final FullContextSummaryProcessor fullSummaryProcessor;
    private final ToolSummaryBuilder toolSummaryBuilder;
    private final ToolSummaryCodec toolSummaryCodec;

    /** 创建不依赖 Spring 的默认管理器，供兼容测试和独立执行入口使用。 */
    public static ModelContextManager defaultService() {
        ConversationProperties properties = new ConversationProperties();
        ContextTokenEstimator estimator = new ContextTokenEstimator();
        tools.jackson.databind.ObjectMapper objectMapper = new tools.jackson.databind.ObjectMapper();
        ToolSummaryCodec codec = new ToolSummaryCodec(objectMapper);
        return new ModelContextManager(new ModelContextBudgetService(estimator, properties, objectMapper),
            new ContextCompressionPlanner(estimator, properties), new ConversationRoundCollapseProcessor(),
            FullContextSummaryProcessor.unavailable(estimator), new ToolSummaryBuilder(null, objectMapper, codec),
            codec);
    }

    /** 兼容旧测试构造方式；未配置摘要模型时仍可验证前两级上下文策略。 */
    public ModelContextManager(ModelContextBudgetService budgetService,
        ContextCompressionPlanner compressionPlanner) {
        this(budgetService, compressionPlanner, new ConversationRoundCollapseProcessor(),
            FullContextSummaryProcessor.unavailable(new ContextTokenEstimator()), unavailableToolSummaryBuilder(),
            new ToolSummaryCodec(new tools.jackson.databind.ObjectMapper()));
    }

    /** 创建管理器并注入全部压缩阶段。 */
    @Autowired
    public ModelContextManager(ModelContextBudgetService budgetService,
        ContextCompressionPlanner compressionPlanner, ConversationRoundCollapseProcessor roundCollapseProcessor,
        FullContextSummaryProcessor fullSummaryProcessor, ToolSummaryBuilder toolSummaryBuilder,
        ToolSummaryCodec toolSummaryCodec) {
        this.budgetService = budgetService;
        this.compressionPlanner = compressionPlanner;
        this.roundCollapseProcessor = roundCollapseProcessor;
        this.fullSummaryProcessor = fullSummaryProcessor;
        this.toolSummaryBuilder = toolSummaryBuilder;
        this.toolSummaryCodec = toolSummaryCodec;
    }

    /**
     * 为一次模型调用生成受预算约束的请求视图。
     *
     * <p>执行步骤：1、从执行上下文读取只读消息；2、生成压缩计划；
     * 3、按计划执行已实现的低成本策略；4、校验最终请求并返回。
     * 原始执行上下文不在这里被覆盖，压缩只影响请求视图，完整事实仍由事件流保存。
     * </p>
     */
    public LlmRequest prepareRequest(AgentExecutionContext context, List<ToolDefinition> tools,
        ThinkingMode thinkingMode) {
        LlmRequest original = new LlmRequest(context.getMessages(), tools, thinkingMode);
        ContextCompressionPlan plan = compressionPlanner.plan(original);
        if (!plan.requiresCompression()) {
            return original;
        }
        LlmRequest working = original;
        if (plan.stages().contains(ContextCompressionStage.TOOL_RESULT_AGING)) {
            LlmRequest compacted = budgetService.compactToolResults(context, working);
            String toolSummary = toolSummaryBuilder.build(context.getToolSummary(), context.getProblemId(),
                context.getCanonicalMessages(), compacted.messages());
            working = replaceToolSummary(compacted, toolSummary, context.getProblemId());
            context.updateToolSummaryAfterCompression(toolSummary);
            context.addCompressedToolMessages(working.messages());
            HarnessLog.event("CONTEXT_TOOL_RESULTS_AGED", context.getTaskId())
                .field("originalTokens", plan.estimatedTokens())
                .field("estimatedTokens", compressionPlanner.plan(working).estimatedTokens()).info();
        }
        if (fits(working)) {
            context.replaceRequestMessages(working.messages());
            return working;
        }
        if (plan.stages().contains(ContextCompressionStage.CONVERSATION_ROUND_COLLAPSE)) {
            working = roundCollapseProcessor.collapse(working);
            HarnessLog.event("CONTEXT_ROUNDS_COLLAPSED", context.getTaskId())
                .field("estimatedTokens", compressionPlanner.plan(working).estimatedTokens())
                .field("messageCount", working.messages().size()).info();
        }
        if (fits(working)) {
            context.replaceRequestMessages(working.messages());
            return working;
        }
        if (plan.stages().contains(ContextCompressionStage.FULL_SUMMARY)) {
            working = fullSummaryProcessor.summarize(working);
            HarnessLog.event("CONTEXT_SUMMARY_GENERATED", context.getTaskId())
                .field("estimatedTokens", compressionPlanner.plan(working).estimatedTokens())
                .field("messageCount", working.messages().size()).info();
        }
        if (!fits(working)) {
            HarnessLog.event("CONTEXT_BUDGET_REJECTED", context.getTaskId())
                .field("estimatedTokens", compressionPlanner.plan(working).estimatedTokens()).warn();
            throw AgentException.conflict("模型上下文超过配置上限，分阶段压缩后仍无法调用");
        }
        context.replaceRequestMessages(working.messages());
        return working;
    }

    /** 使用同一 Token 估算器判断每个阶段的中间请求是否已经满足预算。 */
    private boolean fits(LlmRequest request) {
        return compressionPlanner.fits(request);
    }

    /** 用最新排障进度替换旧系统消息，避免多次压缩后重复占用上下文。 */
    private LlmRequest replaceToolSummary(LlmRequest request, String toolSummary, String problemId) {
        List<LlmMessage> messages = new java.util.ArrayList<>();
        request.messages().stream()
            .filter(message -> !message.content().startsWith(ToolSummaryCodec.CONTEXT_PREFIX))
            .forEach(messages::add);
        String rendered = toolSummaryCodec.renderForModel(toolSummary, problemId);
        if (!rendered.isBlank()) {
            int insertIndex = !messages.isEmpty() && messages.get(0).role() == LlmMessage.Role.SYSTEM ? 1 : 0;
            messages.add(insertIndex, LlmMessage.system(rendered));
        }
        return new LlmRequest(messages, request.tools(), request.thinkingMode());
    }

    /** 创建兼容构造入口使用的未装配工具摘要器，超限时明确拒绝而不是丢失结果。 */
    private static ToolSummaryBuilder unavailableToolSummaryBuilder() {
        tools.jackson.databind.ObjectMapper objectMapper = new tools.jackson.databind.ObjectMapper();
        return new ToolSummaryBuilder(null, objectMapper, new ToolSummaryCodec(objectMapper));
    }
}
