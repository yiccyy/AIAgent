package com.aiagent.agent.task.event;

import com.aiagent.agent.task.enums.TaskOutcome;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;

/**
 * Agent SSE 事件数据，只携带当前事件需要的字段。
 */
@Getter
@Builder(toBuilder = true)
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class AgentTaskEvent {

    private final AgentTaskEventType type;
    private final String taskId;
    /** 任务内持久化事件序号，Redis 重复发布时客户端据此去重。 */
    private final Long eventSequence;
    private final String conversationId;
    private final Long userMessageId;
    private final Long assistantMessageId;
    /** 当前面向用户展示的安全执行阶段，不暴露内部提示词或模型思维。 */
    private final String stage;
    private final String content;
    private final String answer;
    private final String toolCallId;
    private final String toolName;
    /** 工具面向用户的展示名称，不要求客户端理解内部工具名。 */
    private final String displayName;
    /** 工具生命周期状态，供实时进度和历史详情使用。 */
    private final String status;
    /** 工具执行的一句话安全摘要，不包含原始返回内容。 */
    private final String summary;
    /** 当前工具调用耗时，单位为毫秒。 */
    private final Long durationMillis;
    /** 当前工具调用登记的证据数量。 */
    private final Integer evidenceCount;
    private final Boolean success;
    private final Integer modelRequestCount;
    private final List<ToolExecutionResponse> toolExecutions;
    /** 当前任务经过 Harness 接受的业务结果。 */
    private final TaskOutcome outcome;
    /** 是否为普通交流响应；普通交流不需要问题证据闭环。 */
    private final Boolean chatResponse;
    /** 等待用户确认时需要保存的结构化数据。 */
    private final String waitingData;
    /** 任务从创建到终态的实际耗时，单位为毫秒。 */
    private final Long elapsedMillis;
    private final String errorCode;
    private final String errorMessage;

    /** 创建无数据库关联的任务开始事件，供独立执行场景通知客户端。 */
    public static AgentTaskEvent taskStarted(String taskId) {
        return AgentTaskEvent.builder().type(AgentTaskEventType.TASK_STARTED).taskId(taskId).build();
    }

    /** 创建携带会话和消息关联标识的任务开始事件，支持客户端刷新后继续订阅。 */
    public static AgentTaskEvent taskStarted(String taskId, String conversationId,
        Long userMessageId, Long assistantMessageId) {
        return taskStarted(taskId, conversationId, userMessageId, assistantMessageId, null);
    }

    /** 创建带初始阶段的任务开始事件，避免客户端自行猜测答疑或排查模式。 */
    public static AgentTaskEvent taskStarted(String taskId, String conversationId,
        Long userMessageId, Long assistantMessageId, String stage) {
        return AgentTaskEvent.builder().type(AgentTaskEventType.TASK_STARTED).taskId(taskId)
            .conversationId(conversationId).userMessageId(userMessageId)
            .assistantMessageId(assistantMessageId).stage(stage).build();
    }

    /** 创建模型文本增量事件，供客户端按顺序追加展示回答内容。 */
    public static AgentTaskEvent contentDelta(String taskId, String content) {
        return contentDelta(taskId, content, null);
    }

    /** 创建带模式阶段的模型文本增量，保证答疑和排查的最终阶段文案不同。 */
    public static AgentTaskEvent contentDelta(String taskId, String content, String stage) {
        return contentDelta(taskId, content, stage, false);
    }

    /** 创建带闲聊分类的文本增量，让观测层在首段内容时就能排除普通闲聊。 */
    public static AgentTaskEvent contentDelta(String taskId, String content, String stage, boolean chatResponse) {
        return AgentTaskEvent.builder().type(AgentTaskEventType.CONTENT_DELTA).taskId(taskId)
            .content(content).stage(stage).chatResponse(chatResponse ? Boolean.TRUE : null).build();
    }

    /** 创建阶段变化事件，供前端实时展示后端已经确认的执行阶段。 */
    public static AgentTaskEvent stageChanged(String taskId, String stage) {
        return AgentTaskEvent.builder().type(AgentTaskEventType.STAGE_CHANGED).taskId(taskId)
            .stage(stage).build();
    }

    /** 创建工具开始事件，通知客户端某个模型工具调用已经进入执行阶段。 */
    public static AgentTaskEvent toolCallStarted(String taskId, String toolCallId, String toolName) {
        return toolCallStarted(taskId, toolCallId, toolName, null);
    }

    /** 创建带执行阶段的工具开始事件，区分知识检索和问题排查工具执行。 */
    public static AgentTaskEvent toolCallStarted(String taskId, String toolCallId, String toolName,
        String stage) {
        return toolEventBuilder(AgentTaskEventType.TOOL_CALL_STARTED, taskId, toolCallId, toolName)
            .stage(stage).build();
    }

    /** 创建带用户展示名称的工具开始事件，避免前端直接显示内部工具名。 */
    public static AgentTaskEvent toolCallStarted(String taskId, String toolCallId, String toolName,
        String stage, String displayName) {
        return toolEventBuilder(AgentTaskEventType.TOOL_CALL_STARTED, taskId, toolCallId, toolName)
            .stage(stage).displayName(displayName).status("RUNNING").summary("正在查询").build();
    }

    /** 创建脱敏的工具完成事件，只暴露工具关联信息和成功标识。 */
    public static AgentTaskEvent toolCallCompleted(String taskId, ToolExecutionResponse execution) {
        return toolEventBuilder(AgentTaskEventType.TOOL_CALL_COMPLETED, taskId, execution.getToolCallId(),
            null).displayName(execution.getDisplayName()).status(execution.getStatus())
            .summary(execution.getSummary()).durationMillis(execution.getDurationMillis())
            .evidenceCount(execution.getEvidenceCount()).success(execution.isSuccess()).build();
    }

    /** 创建任务完成事件，向客户端返回最终回答和工具执行摘要。
     *
     * 构造步骤：1、接收最终回答和任务摘要；2、复制工具执行结果；
     * 3、构造任务完成事件。
     */
    public static AgentTaskEvent taskCompleted(String taskId, String answer, int modelRequestCount,
        List<ToolExecutionResponse> toolExecutions) {
        return taskCompleted(taskId, answer, modelRequestCount, toolExecutions, null);
    }

    /** 创建带实际耗时的任务完成事件，客户端据此展示服务端权威耗时。 */
    public static AgentTaskEvent taskCompleted(String taskId, String answer, int modelRequestCount,
        List<ToolExecutionResponse> toolExecutions, Long elapsedMillis) {
        return taskCompleted(taskId, answer, modelRequestCount, toolExecutions, elapsedMillis,
            TaskOutcome.CONTINUE, null);
    }

    /** 创建带业务结果的任务完成事件，保证任务收尾不再猜测默认结果。 */
    public static AgentTaskEvent taskCompleted(String taskId, String answer, int modelRequestCount,
        List<ToolExecutionResponse> toolExecutions, Long elapsedMillis, TaskOutcome outcome, String waitingData) {
        return AgentTaskEvent.builder().type(AgentTaskEventType.TASK_COMPLETED).taskId(taskId).answer(answer)
            .modelRequestCount(modelRequestCount).toolExecutions(List.copyOf(toolExecutions))
            .elapsedMillis(elapsedMillis).outcome(outcome).waitingData(waitingData).build();
    }

    /** 创建普通交流完成事件，使用 CONTINUE 保持当前 Problem 可继续排查。 */
    public static AgentTaskEvent chatCompleted(String taskId, String answer, int modelRequestCount,
        Long elapsedMillis) {
        return AgentTaskEvent.builder().type(AgentTaskEventType.TASK_COMPLETED).taskId(taskId).answer(answer)
            .modelRequestCount(modelRequestCount).toolExecutions(List.of()).elapsedMillis(elapsedMillis)
            .outcome(TaskOutcome.CONTINUE).chatResponse(true).build();
    }

    /** 创建不泄露内部细节的任务失败事件，供客户端结束当前任务。 */
    public static AgentTaskEvent taskFailed(String taskId, String errorCode, String errorMessage) {
        return taskFailed(taskId, errorCode, errorMessage, null);
    }

    /** 创建带实际耗时的任务失败事件，避免页面把等待依赖的时间误判为无响应。 */
    public static AgentTaskEvent taskFailed(String taskId, String errorCode, String errorMessage,
        Long elapsedMillis) {
        return AgentTaskEvent.builder().type(AgentTaskEventType.TASK_FAILED).taskId(taskId).errorCode(errorCode)
            .errorMessage(errorMessage).elapsedMillis(elapsedMillis).build();
    }

    /** 创建带失败回答的终态事件，支持实时展示和断线恢复后保持内容一致。 */
    public static AgentTaskEvent taskFailed(String taskId, String errorCode, String errorMessage,
        String answer, Long elapsedMillis) {
        return AgentTaskEvent.builder().type(AgentTaskEventType.TASK_FAILED).taskId(taskId).errorCode(errorCode)
            .errorMessage(errorMessage).answer(answer).elapsedMillis(elapsedMillis).build();
    }

    /** 创建工具事件公共字段，避免工具开始和完成事件重复组装相同关联信息。 */
    private static AgentTaskEventBuilder toolEventBuilder(AgentTaskEventType type, String taskId,
        String toolCallId, String toolName) {
        // 评测和前端都需要知道实际工具名；参数和结果仍由其他层负责脱敏。
        return AgentTaskEvent.builder().type(type).taskId(taskId).toolCallId(toolCallId).toolName(toolName);
    }
}
