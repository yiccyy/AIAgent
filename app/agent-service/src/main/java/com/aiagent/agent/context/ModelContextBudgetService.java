package com.aiagent.agent.context;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.config.properties.AppProperties.ConversationProperties;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.LlmRequest;
import com.aiagent.agent.llm.model.ThinkingMode;
import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.observability.HarnessLog;
import com.aiagent.agent.tool.model.ToolDefinition;

import java.util.ArrayList;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

/**
 * 在每次模型调用前构建受预算约束的上下文。
 *
 * <p>执行步骤：1、估算完整模型请求；2、按时间顺序缩减较早工具结果；
 * 3、重新估算并更新上下文；4、仍然超限时明确拒绝本轮调用。</p>
 */
@Component
public class ModelContextBudgetService {

    private static final String REFERENCE_ONLY_MODE = "REFERENCE_ONLY";
    private static final String COMPACTED_REASON = "OLD_TOOL_RESULT_COMPACTED";

    private final ContextTokenEstimator tokenEstimator;
    private final ConversationProperties conversationProperties;
    private final ObjectMapper objectMapper;

    public ModelContextBudgetService(ContextTokenEstimator tokenEstimator,
        ConversationProperties conversationProperties, ObjectMapper objectMapper) {
        this.tokenEstimator = tokenEstimator;
        this.conversationProperties = conversationProperties;
        this.objectMapper = objectMapper;
    }

    /** 创建兼容旧测试构造方式的默认预算服务。 */
    public static ModelContextBudgetService defaultService() {
        return new ModelContextBudgetService(new ContextTokenEstimator(), new ConversationProperties(),
            new ObjectMapper());
    }

    /**
     * 构建本轮模型请求；只在超出预算时缩减历史工具结果，避免每轮产生摘要调用。
     * 压缩不修改完整运行期消息，任务结束后由工具摘要服务保存压缩结果。
     *
     * @param context 当前任务上下文
     * @param tools 本轮可用工具定义
     * @param thinkingMode 本轮思考模式
     * @return 预算校验通过的模型请求
     */
    public LlmRequest prepareRequest(AgentExecutionContext context, List<ToolDefinition> tools,
        ThinkingMode thinkingMode) {
        List<LlmMessage> originalMessages = context.getMessages();
        LlmRequest originalRequest = new LlmRequest(originalMessages, tools, thinkingMode);
        int originalTokens = tokenEstimator.estimateRequestTokens(originalRequest);
        if (fits(originalTokens)) {
            return originalRequest;
        }
        LlmRequest compactedRequest = compactToolResults(context, originalRequest);
        int compactedTokens = tokenEstimator.estimateRequestTokens(compactedRequest);
        if (!fits(compactedTokens)) {
            HarnessLog.event("CONTEXT_BUDGET_REJECTED", context.getTaskId())
                .field("originalTokens", originalTokens).field("compactedTokens", compactedTokens)
                .field("maxContextTokens", conversationProperties.getMaxContextTokens()).warn();
            throw AgentException.conflict("模型上下文超过配置上限，无法在有限缩减后继续调用");
        }
        HarnessLog.event("CONTEXT_COMPACTED", context.getTaskId()).field("originalTokens", originalTokens)
            .field("compactedTokens", compactedTokens).field("messageCount", compactedRequest.messages().size()).info();
        return compactedRequest;
    }

    /** 只执行工具结果老化，不判断最终预算，供上下文管理器继续执行后续阶段。 */
    public LlmRequest compactToolResults(AgentExecutionContext context, LlmRequest request) {
        List<LlmMessage> compactedMessages = compactMessagesUntilFit(request.messages(), request.tools(),
            request.thinkingMode());
        return new LlmRequest(compactedMessages, request.tools(), request.thinkingMode());
    }

    /** 兼容旧调用方的工具结果老化入口，保留统一请求结构。 */
    public LlmRequest compactToolResults(AgentExecutionContext context, List<ToolDefinition> tools,
        ThinkingMode thinkingMode) {
        return compactToolResults(context, new LlmRequest(context.getMessages(), tools, thinkingMode));
    }

    /** 从最早的工具消息开始缩减，优先保留最新工具结果。 */
    private List<LlmMessage> compactMessagesUntilFit(List<LlmMessage> messages,
        List<ToolDefinition> tools, ThinkingMode thinkingMode) {
        List<LlmMessage> compacted = new ArrayList<>(messages);
        int latestToolIndex = latestToolMessageIndex(messages);
        for (int index = 0; index < messages.size(); index++) {
            //最新的一次工具类型的步骤处理，原样保留
            if (index == latestToolIndex || messages.get(index).role() != LlmMessage.Role.TOOL) {
                continue;
            }
            //压缩
            compacted.set(index, compactToolMessage(messages.get(index)));
            //当前这个工具压缩完，检查是否降到阈值以内，是的话结束压缩
            if (fits(estimate(compacted, tools, thinkingMode))) {
                return compacted;
            }
        }
        for (int index = 0; index < messages.size(); index++) {
            if (messages.get(index).role() != LlmMessage.Role.TOOL) {
                continue;
            }
            compacted.set(index, compactToolMessage(compacted.get(index)));
            if (fits(estimate(compacted, tools, thinkingMode))) {
                return compacted;
            }
        }
        return compacted;
    }

    /** 将旧工具消息变成可回读的元信息，保留工具调用结构和证据关联。 */
    private LlmMessage compactToolMessage(LlmMessage message) {
        List<com.aiagent.agent.tool.model.ToolResult> results = message.toolResults().stream()
            .map(result -> new com.aiagent.agent.tool.model.ToolResult(result.toolCallId(), result.toolName(),
                compactToolResult(result.content(), result.snapshotKey()), result.snapshotKey()))
            .toList();
        return LlmMessage.tool(results);
    }

    /** 保留状态、完整性、证据和回读入口，避免旧结果压缩后变成无意义的省略提示。 */
    private String compactToolResult(String content, String snapshotKey) {
        ObjectNode compacted = objectMapper.createObjectNode();
        try {
            JsonNode source = objectMapper.readTree(content);
            copyField(source, compacted, "status");
            copyField(source, compacted, "description");
            copyField(source, compacted, "totalCharacters");
            copyField(source, compacted, "evidenceIds");
            copyField(source, compacted, "snapshotKey");
            copyField(source, compacted, "readTool");
        } catch (JacksonException exception) {
            compacted.put("status", "COMPACTED");
        }
        if (!compacted.has("snapshotKey") && snapshotKey != null && !snapshotKey.isBlank()) {
            compacted.put("snapshotKey", snapshotKey);
            compacted.put("readTool", "readToolResultSnapshot");
        }
        compacted.put("resultMode", REFERENCE_ONLY_MODE);
        compacted.put("resultComplete", false);
        compacted.put("omittedReason", COMPACTED_REASON);
        return compacted.toString();
    }

    /** 只复制已存在的字段，避免压缩过程凭空构造证据或工具执行事实。 */
    private void copyField(JsonNode source, ObjectNode target, String fieldName) {
        if (source != null && source.has(fieldName)) {
            target.set(fieldName, source.get(fieldName));
        }
    }

    /** 统计完整消息、工具定义和结构字段的估算 Token。 */
    private int estimate(List<LlmMessage> messages, List<ToolDefinition> tools, ThinkingMode thinkingMode) {
        return tokenEstimator.estimateRequestTokens(new LlmRequest(messages, tools, thinkingMode));
    }

    /** 判断估算值是否在本次模型调用的上下文上限内。 */
    private boolean fits(int estimatedTokens) {
        return estimatedTokens <= conversationProperties.getMaxContextTokens();
    }

    /** 找到最新工具消息，第一轮缩减时保留它以维持当前调查连续性。 */
    private int latestToolMessageIndex(List<LlmMessage> messages) {
        for (int index = messages.size() - 1; index >= 0; index--) {
            if (messages.get(index).role() == LlmMessage.Role.TOOL) {
                return index;
            }
        }
        return -1;
    }
}
