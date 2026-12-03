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
    private final ToolInteractionCollapseProcessor toolInteractionCollapseProcessor;
    private final FullContextSummaryProcessor fullSummaryProcessor;
    private final ToolSummaryBuilder toolSummaryBuilder;
    private final ToolSummaryCodec toolSummaryCodec;
    private ProblemContextService problemContextService;
    private com.aiagent.agent.observability.management.RuntimeObservationRecorder observationRecorder;

    /** 观测开关关闭时保持上下文处理行为，采集只保存估算数值和阶段状态。 */
    @Autowired(required = false)
    public void setObservationRecorder(
        com.aiagent.agent.observability.management.RuntimeObservationRecorder recorder) {
        this.observationRecorder = recorder;
    }

    /** 接入持久化短期记忆，测试和无任务执行入口保持原有构造方式。 */
    @Autowired
    public void setProblemContextService(ProblemContextService service) {
        this.problemContextService = service;
    }

    /** 创建不依赖 Spring 的默认管理器，供兼容测试和独立执行入口使用。 */
    public static ModelContextManager defaultService() {
        ConversationProperties properties = new ConversationProperties();
        ContextTokenEstimator estimator = new ContextTokenEstimator();
        tools.jackson.databind.ObjectMapper objectMapper = new tools.jackson.databind.ObjectMapper();
        ToolSummaryCodec codec = new ToolSummaryCodec(objectMapper);
        return new ModelContextManager(new ModelContextBudgetService(estimator, properties, objectMapper),
            new ContextCompressionPlanner(estimator, properties), new ToolInteractionCollapseProcessor(),
            FullContextSummaryProcessor.unavailable(estimator), new ToolSummaryBuilder(null, objectMapper, codec),
            codec);
    }

    /** 兼容旧测试构造方式；未配置摘要模型时仍可验证前两级上下文策略。 */
    public ModelContextManager(ModelContextBudgetService budgetService,
        ContextCompressionPlanner compressionPlanner) {
        this(budgetService, compressionPlanner, new ToolInteractionCollapseProcessor(),
            FullContextSummaryProcessor.unavailable(new ContextTokenEstimator()), unavailableToolSummaryBuilder(),
            new ToolSummaryCodec(new tools.jackson.databind.ObjectMapper()));
    }

    /** 创建管理器并注入全部压缩阶段。 */
    @Autowired
    public ModelContextManager(ModelContextBudgetService budgetService,
        ContextCompressionPlanner compressionPlanner, ToolInteractionCollapseProcessor toolInteractionCollapseProcessor,
        FullContextSummaryProcessor fullSummaryProcessor, ToolSummaryBuilder toolSummaryBuilder,
        ToolSummaryCodec toolSummaryCodec) {
        this.budgetService = budgetService;
        this.compressionPlanner = compressionPlanner;
        this.toolInteractionCollapseProcessor = toolInteractionCollapseProcessor;
        this.fullSummaryProcessor = fullSummaryProcessor;
        this.toolSummaryBuilder = toolSummaryBuilder;
        this.toolSummaryCodec = toolSummaryCodec;
    }

    /** 兼容独立调用，未明确提供轮次时保留未知，不读取可变化计数猜测归属。 */
    public LlmRequest prepareRequest(AgentExecutionContext context, List<ToolDefinition> tools,
        ThinkingMode thinkingMode) {
        return prepareRequest(context, tools, thinkingMode, null);
    }

    /**
     * 为明确模型轮次生成受预算约束的请求视图。
     * 1、生成预算计划；2、需要压缩才记录阶段开始；3、分层压缩并保存可继续使用的历史；
     * 4、将成功、失败或取消更新到同一节点。未压缩只记录不适用预算，不虚构执行。
     */
    public LlmRequest prepareRequest(AgentExecutionContext context, List<ToolDefinition> tools,
        ThinkingMode thinkingMode, Integer modelRound) {
        LlmRequest original = new LlmRequest(context.getMessages(), tools, thinkingMode);
        ContextCompressionPlan plan = compressionPlanner.plan(original);
        if (!plan.requiresCompression()) {
            if (observationRecorder != null) {
                observationRecorder.contextNotApplied(context.getTaskId(), modelRound, plan.estimatedTokens(),
                    plan.maxContextTokens());
            }
            return original;
        }
        var stage = observationRecorder == null ? null
            : observationRecorder.startStage(context.getTaskId(), "CONTEXT_COMPRESS", modelRound);
        try {
            LlmRequest result = compress(context, original, plan);
            recordContext(stage, plan, result, "SUCCEEDED", null);
            return result;
        } catch (RuntimeException exception) {
            boolean cancelled = exception instanceof java.util.concurrent.CancellationException
                || Thread.currentThread().isInterrupted();
            recordContext(stage, plan, null, cancelled ? "CANCELLED" : "FAILED",
                cancelled ? "CANCELLED" : "CONTEXT_COMPRESSION_FAILED");
            throw exception;
        }
    }

    /** 统一压缩入口保证所有提前返回都经过观测收口，避免只采到最慢的一层。 */
    private LlmRequest compress(AgentExecutionContext context, LlmRequest original, ContextCompressionPlan plan) {
        if (!plan.requiresCompression()) {
            return original;
        }
        LlmRequest working = original;
        if (plan.stages().contains(ContextCompressionStage.TOOL_RESULT_AGING)) {
            working = ageToolResults(context, working, plan.estimatedTokens());
        }
        if (fits(working)) {
            return acceptCompression(context, working);
        }
        if (plan.stages().contains(ContextCompressionStage.TOOL_INTERACTION_COLLAPSE)) {
            working = toolInteractionCollapseProcessor.collapse(working,
                toolSummaryCodec.readToolCallIds(context.getToolSummary(), context.getProblemId()));
            HarnessLog.event("CONTEXT_TOOL_INTERACTIONS_COLLAPSED", context.getTaskId())
                .field("estimatedTokens", compressionPlanner.plan(working).estimatedTokens())
                .field("messageCount", working.messages().size()).info();
        }
        if (fits(working)) {
            return acceptCompression(context, working);
        }
        if (plan.stages().contains(ContextCompressionStage.FULL_SUMMARY)) {
            working = fullSummaryProcessor.summarize(working,
                com.aiagent.agent.llm.model.ModelCallScope.summaryTask(context.getTaskId()));
            HarnessLog.event("CONTEXT_SUMMARY_GENERATED", context.getTaskId())
                .field("estimatedTokens", compressionPlanner.plan(working).estimatedTokens())
                .field("messageCount", working.messages().size()).info();
        }
        if (!fits(working)) {
            HarnessLog.event("CONTEXT_BUDGET_REJECTED", context.getTaskId())
                .field("estimatedTokens", compressionPlanner.plan(working).estimatedTokens()).warn();
            throw AgentException.conflict("模型上下文超过配置上限，分阶段压缩后仍无法调用");
        }
        return acceptCompression(context, working);
    }

    /** 压缩率使用估算Token，阶段沿用准备时捕获的明确轮次与真实起点。 */
    private void recordContext(com.aiagent.agent.observability.management.ObservedStage stage,
        ContextCompressionPlan plan, LlmRequest result, String status, String errorClass) {
        if (observationRecorder != null) {
            Integer after = result == null ? null : compressionPlanner.plan(result).estimatedTokens();
            observationRecorder.finishContext(stage, status, errorClass, plan.estimatedTokens(), after,
                plan.maxContextTokens());
        }
    }

    /** 生成工具结果简版和排查进度，完整历史只在最终预算通过后保存。 */
    private LlmRequest ageToolResults(AgentExecutionContext context, LlmRequest request, int originalTokens) {
        LlmRequest compacted = budgetService.compactToolResults(context, request);
        String toolSummary = toolSummaryBuilder.build(context.getToolSummary(), context.getProblemId(),
            context.getCanonicalMessages(), compacted.messages());
        LlmRequest working = replaceToolSummary(compacted, toolSummary, context.getProblemId());
        context.updateToolSummaryAfterCompression(toolSummary);
        context.addCompressedToolMessages(working.messages());
        HarnessLog.event("CONTEXT_TOOL_RESULTS_AGED", context.getTaskId())
            .field("originalTokens", originalTokens)
            .field("estimatedTokens", compressionPlanner.plan(working).estimatedTokens()).info();
        return working;
    }

    /** 预算通过后先保存完整压缩历史，再让后续轮次继续使用，避免保存半成品。 */
    private LlmRequest acceptCompression(AgentExecutionContext context, LlmRequest request) {
        if (problemContextService != null && context.getHistoryUser() != null) {
            problemContextService.save(context, request.messages());
            context.acceptCompressedHistory(request.messages());
        } else {
            context.replaceRequestMessages(request.messages());
        }
        return request;
    }

    /** 使用同一 Token 估算器判断每个阶段的中间请求是否已经满足预算。 */
    private boolean fits(LlmRequest request) {
        return compressionPlanner.fits(request);
    }

    /** 用最新排障进度替换旧系统消息，避免多次压缩后重复占用上下文。 */
    private LlmRequest replaceToolSummary(LlmRequest request, String toolSummary, String problemId) {
        List<LlmMessage> messages = new java.util.ArrayList<>();
        request.messages().stream()
            .filter(message -> message.role() != LlmMessage.Role.SYSTEM
                || !message.content().startsWith(ToolSummaryCodec.CONTEXT_PREFIX))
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
