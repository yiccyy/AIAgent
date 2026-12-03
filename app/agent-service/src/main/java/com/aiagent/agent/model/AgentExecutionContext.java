package com.aiagent.agent.model;

import com.aiagent.agent.conversation.enums.ConversationMode;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.conversation.entity.ConversationEventEntity;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.task.enums.TaskOutcome;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolCallLimitTracker;
import com.aiagent.agent.tool.model.ToolCallValidationResult;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.model.ToolResult;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.Getter;

/**
 * 保存单次 Agent 任务的模型消息、工具次数限制和工具执行结果。
 */
public class AgentExecutionContext {

    @Getter
    /** 当前后台任务标识，用于事件、日志和持久化关联。 */
    private final String taskId;

    @Getter
    /** 当前会话标识，用于加载和更新会话上下文。 */
    private final String conversationId;

    @Getter
    /** 当前问题标识，知识答疑模式为空。 */
    private final String problemId;

    @Getter
    /** 当前会话模式，决定是否启用排障专用工具和最终原因门禁。 */
    private final ConversationMode mode;

    @Getter
    /** 当前执行实例标识，用于所有 Harness 写入校验。 */
    private final String executorId;

    @Getter
    /** 当前任务执行权版本。 */
    private final long executionVersion;

    @Getter
    /** 当前用户消息数据库主键。 */
    private final Long userMessageId;

    @Getter
    /** 当前助手消息数据库主键。 */
    private final Long assistantMessageId;

    @Getter
    /** 已发起的模型请求次数。 */
    private int modelRequestCount;

    /** 用单调时钟记录本次任务的起始时间，避免系统时间回拨影响耗时。 */
    private final long requestStartNanos;
    /** 保证多线程流事件只记录一次首个内容块。 */
    private final AtomicBoolean firstContentOutputLogged;
    /** 当前任务发送给模型的消息上下文。 */
    private final List<LlmMessage> messages;
    /** 当前模型请求使用的消息版本；为空时直接使用完整运行期消息。 */
    private List<LlmMessage> requestMessages;
    /** 当前问题历史的持久化信息，仅由主循环更新。 */
    @Getter
    private UserRequestContext historyUser;
    @Getter
    private long historyVersion;
    @Getter
    private long historyEventSequence;
    /** 当前任务已完成的工具结果，只在批次汇聚点追加。 */
    private final List<ToolExecutionResult> toolExecutions;
    /** 标记本次任务是否执行过上下文压缩，用于任务结束后持久化工具摘要。 */
    private boolean toolSummaryRefreshNeeded;
    /** 当前问题的结构化工具排障进度；压缩成功后立即更新，任务结束后再持久化。 */
    private String toolSummary;
    /** 保存本次任务产生过的压缩工具消息，后续完整摘要不能覆盖这些工具证据。 */
    private final List<LlmMessage> compressedToolMessages;
    @Getter
    /** 当前任务经过 Harness 接受的业务结果，空值表示模型尚未取得结束许可。 */
    private TaskOutcome taskOutcome;
    @Getter
    /** 等待用户确认时需要持久化到 Problem 的结构化数据。 */
    private String waitingData;
    /** 结束工具已携带的自然语言回答；为空时继续使用原来的下一轮模型回答。 */
    private String acceptedAnswer;
    /** 负责任务总次数、单轮次数和重复调用次数限制。 */
    private final ToolCallLimitTracker toolCallLimitTracker;

    /**
     * 创建无持久化任务的执行上下文，主要用于独立执行和测试场景。
     *
     * 执行步骤：1、生成任务标识；2、保存请求开始时间；3、复制初始消息；
     * 4、初始化首字状态、工具执行结果和调用次数限制。
     */
    public AgentExecutionContext(List<LlmMessage> initialMessages, long requestStartNanos,
        ToolCallLimitTracker toolCallLimitTracker) {
        this(UUID.randomUUID().toString(), null, null, null, initialMessages,
            null, null, 0, requestStartNanos, toolCallLimitTracker);
    }

    /**
     * 从数据库任务创建模型执行上下文，保留任务和消息标识以便事件回填。
     *
     * 执行步骤：1、接收数据库任务和消息标识；2、复制模型上下文；
     * 3、初始化首字状态、工具执行结果和调用次数限制。
     */
    public AgentExecutionContext(String taskId, String conversationId, Long userMessageId,
        Long assistantMessageId, List<LlmMessage> initialMessages, long requestStartNanos,
        ToolCallLimitTracker toolCallLimitTracker) {
        this(taskId, conversationId, userMessageId, assistantMessageId, initialMessages,
            null, null, 0, requestStartNanos, toolCallLimitTracker);
    }

    /** 创建带问题归属和执行权的上下文，保证 Harness 控制工具只能操作当前任务。 */
    public AgentExecutionContext(String taskId, String conversationId, Long userMessageId,
        Long assistantMessageId, List<LlmMessage> initialMessages, String problemId, String executorId,
        long executionVersion, long requestStartNanos, ToolCallLimitTracker toolCallLimitTracker) {
        this(taskId, conversationId, userMessageId, assistantMessageId, initialMessages,
            ConversationMode.PROBLEM, problemId, executorId, executionVersion, requestStartNanos,
            toolCallLimitTracker);
    }

    /**
     * 创建完整任务上下文，区分知识答疑和问题排查的完成条件，并保存当前执行权。
     *
     * 初始化步骤：1、保存会话模式和问题标识；2、保存执行权信息；
     * 3、初始化消息和工具状态。
     * 显式传入模式是因为知识答疑和问题排查的完成条件不同。
     */
    public AgentExecutionContext(String taskId, String conversationId, Long userMessageId,
        Long assistantMessageId, List<LlmMessage> initialMessages, ConversationMode mode, String problemId,
        String executorId, long executionVersion, long requestStartNanos,
        ToolCallLimitTracker toolCallLimitTracker) {
        this.taskId = taskId;
        this.conversationId = conversationId;
        this.problemId = problemId;
        this.mode = mode == null ? ConversationMode.PROBLEM : mode;
        this.executorId = executorId;
        this.executionVersion = executionVersion;
        this.userMessageId = userMessageId;
        this.assistantMessageId = assistantMessageId;
        this.requestStartNanos = requestStartNanos;
        this.firstContentOutputLogged = new AtomicBoolean();
        this.messages = new ArrayList<>(initialMessages);
        this.requestMessages = null;
        this.toolExecutions = new ArrayList<>();
        this.toolSummaryRefreshNeeded = false;
        this.toolSummary = "";
        this.compressedToolMessages = new ArrayList<>();
        this.taskOutcome = null;
        this.waitingData = null;
        this.acceptedAnswer = null;
        this.toolCallLimitTracker = toolCallLimitTracker;
    }

    /** 恢复历史时记录保存版本和已读事件位置，后续压缩直接使用这两个位置。 */
    public void initializeHistory(UserRequestContext user, long version, long eventSequence) {
        historyUser = user;
        historyVersion = version;
        historyEventSequence = eventSequence;
    }

    /** 只有数据库保存成功才能推进内存版本。 */
    public void setHistoryVersion(long version) {
        historyVersion = version;
    }

    /** 已提交事件在主循环汇聚后推进位置，不依赖 Redis 是否成功。 */
    public void acceptHistoryEvents(List<ConversationEventEntity> events) {
        for (ConversationEventEntity event : events) {
            historyEventSequence = Math.max(historyEventSequence, event.getSequenceNo());
        }
    }

    /** 保存后的压缩内容继续供本任务使用，原始内容由数据库保留，避免内存重复积累。 */
    public void acceptCompressedHistory(List<LlmMessage> replacement) {
        messages.clear();
        messages.addAll(replacement);
        requestMessages = null;
        compressedToolMessages.clear();
    }

    /** 原子记录首个模型文本输出，保证并发流只产生一次首字延迟指标。 */
    public boolean markFirstContentOutput() {
        // 模型流可能切换执行线程，使用原子状态保证同一次运行
        // 只记录一条接口首字耗时。
        return firstContentOutputLogged.compareAndSet(false, true);
    }

    /** 使用单调时钟计算本次 Agent 请求已耗时长，避免系统时间回拨影响指标。 */
    public long getRequestElapsedMillis() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - requestStartNanos);
    }

    /** 返回只读模型消息视图，防止并发工具分支直接修改上下文。 */
    public List<LlmMessage> getMessages() {
        return List.copyOf(requestMessages == null ? messages : requestMessages);
    }

    /** 返回未经过上下文压缩的完整运行期消息，供后续证据回溯和调试使用。 */
    public List<LlmMessage> getCanonicalMessages() {
        return List.copyOf(messages);
    }

    /** 返回只读工具结果视图，保证工具批次只能在统一汇聚点更新。 */
    public List<ToolExecutionResult> getToolExecutions() {
        return List.copyOf(toolExecutions);
    }

    /** 在模型调用前更新临时请求消息，不覆盖完整运行期消息。 */
    public void replaceMessages(List<LlmMessage> replacement) {
        replaceRequestMessages(replacement);
    }

    /** 保存上下文管理器生成的请求消息，后续轮次继续复用以避免重复压缩。 */
    public void replaceRequestMessages(List<LlmMessage> replacement) {
        requestMessages = new ArrayList<>(replacement);
    }

    /** 保存完整助手消息并递增模型请求次数，供下一轮上下文和调用预算使用。 */
    public void addModelMessage(LlmMessage message) {
        messages.add(message);
        if (requestMessages != null) {
            requestMessages.add(message);
        }
        modelRequestCount++;
    }

    /** 将整批工具响应追加到模型消息历史，作为下一轮推理输入。 */
    public void addToolResponseMessage(List<ToolResult> toolResults) {
        LlmMessage message = LlmMessage.tool(toolResults);
        messages.add(message);
        if (requestMessages != null) {
            requestMessages.add(message);
        }
    }

    /** 在工具预算耗尽时追加系统约束，强制模型基于已有证据结束任务。 */
    public void addSystemMessage(LlmMessage systemMessage) {
        messages.add(systemMessage);
        if (requestMessages != null) {
            requestMessages.add(systemMessage);
        }
    }

    /** 在工具批次完成后统一追加结果，供最终事件展示工具执行摘要。 */
    public void addToolExecutions(List<ToolExecutionResult> executions) {
        toolExecutions.addAll(executions);
    }

    /** 标记工具摘要需要在压缩完成后持久化，避免事件写入链路重复触发摘要。 */
    public void markToolSummaryRefreshNeeded() {
        toolSummaryRefreshNeeded = true;
    }

    /** 判断本次任务是否发生过需要落库的工具结果压缩。 */
    public boolean isToolSummaryRefreshNeeded() {
        return toolSummaryRefreshNeeded;
    }

    /** 初始化从短期记忆恢复的工具排障进度，不触发持久化标记。 */
    public void initializeToolSummary(String toolSummary) {
        this.toolSummary = toolSummary == null ? "" : toolSummary;
    }

    /** 在工具结果压缩校验通过后更新排障进度，并标记任务结束时需要持久化。 */
    public void updateToolSummaryAfterCompression(String toolSummary) {
        this.toolSummary = toolSummary == null ? "" : toolSummary;
        this.toolSummaryRefreshNeeded = true;
    }

    /** 返回当前问题的结构化工具排障进度。 */
    public String getToolSummary() {
        return toolSummary;
    }

    /** 记录一次工具结果压缩，供任务结束时生成持久化工具摘要。 */
    public void addCompressedToolMessages(List<LlmMessage> messages) {
        if (messages == null) {
            return;
        }
        messages.stream().filter(message -> message.role() == LlmMessage.Role.TOOL)
            .forEach(compressedToolMessages::add);
    }

    /** 返回本次任务产生的压缩工具消息，避免完整历史摘要覆盖工具事实。 */
    public List<LlmMessage> getCompressedToolMessages() {
        return List.copyOf(compressedToolMessages);
    }

    /**
     * 在工具批次汇聚点接受任务结果，禁止并发工具分支直接修改执行上下文。
     * 执行步骤：1、拒绝空结果；2、拒绝同一任务产生冲突结果；3、保存等待数据。
     */
    public void acceptTaskOutcome(TaskOutcome outcome, String waitingData) {
        acceptTaskOutcome(outcome, waitingData, null);
    }

    /** 接受任务结果和可选的自然语言回答，支持结束工具一次完成任务。 */
    public void acceptTaskOutcome(TaskOutcome outcome, String waitingData, String answer) {
        if (outcome == null) {
            throw new IllegalArgumentException("任务结果不能为空");
        }
        if (taskOutcome != null && taskOutcome != outcome) {
            throw new IllegalStateException("同一任务不能提交多个不同结果");
        }
        this.taskOutcome = outcome;
        this.waitingData = waitingData;
        if (answer != null && !answer.isBlank()) {
            this.acceptedAnswer = answer.trim();
        }
    }

    /** 返回结束工具提交的回答；为空时由主循环保留两阶段模型回答流程。 */
    public String getAcceptedAnswer() {
        return acceptedAnswer;
    }

    /** 校验模型本轮工具调用是否符合任务预算和重复调用约束。
     *
     * 校验步骤：1、将模型请求的工具调用交给次数限制组件；
     * 2、返回每个调用的校验结果。
     */
    public List<ToolCallValidationResult> evaluateToolCalls(List<ToolCall> toolCalls) {
        return toolCallLimitTracker.validate(toolCalls);
    }

    /** 判断是否必须关闭工具能力并进入最终回答阶段。 */
    public boolean isToolCallLimitReached() {
        return toolCallLimitTracker.isLimitReached();
    }

    /** 返回当前任务还可请求的工具调用数量，供下一轮模型请求做预算判断。 */
    public int getRemainingToolCalls() {
        return toolCallLimitTracker.getRemainingCalls();
    }
}
