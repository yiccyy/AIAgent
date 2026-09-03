package com.aiagent.agent.tool.internal;

import com.aiagent.agent.problem.service.EvidenceLoopService;
import com.aiagent.agent.task.enums.TaskOutcome;
import com.aiagent.agent.tool.model.PreparedToolExecution;
import com.aiagent.agent.tool.model.ToolErrorType;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.model.ToolResultStatus;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Agent 内部证据工具。
 *
 * <p>这些工具只负责写入和校验状态，不访问外部系统；真正的 MyBatis 操作由
 * {@link EvidenceLoopService} 通过数据库专用线程池执行。</p>
 */
@Component
@RequiredArgsConstructor
public class AgentControlToolProvider {

    /** 固定内部工具名称，保证提示词、模型调用和历史数据保持兼容。 */
    public static final String RECORD_POSSIBLE_RESON = "recordPossibleReson";
    public static final String UPDATE_POSSIBLE_REASON_STATUS = "updatePossibleReasonStatus";
    public static final String RECORD_FINAL_REASON = "recordFinalReason";
    public static final String SUBMIT_TASK_OUTCOME = "submitTaskOutcome";

    private final EvidenceLoopService evidenceLoopService;
    private final ObjectMapper objectMapper;

    /** 返回证据闭环需要的内部工具，供模型选择；外部 MCP 工具不能覆盖这些名称。 */
    public List<ToolCallback> getTools() {
        return List.of(callback(RECORD_POSSIBLE_RESON, "记录一个待验证的可能原因", possibleReasonSchema()),
            callback(UPDATE_POSSIBLE_REASON_STATUS, "用证据更新可能原因状态", updateReasonSchema()),
            callback(RECORD_FINAL_REASON, "在证据门禁通过后记录最终原因", finalReasonSchema()),
            callback(SUBMIT_TASK_OUTCOME, "结束当前任务但不提交最终原因", taskOutcomeSchema()));
    }

    /** 返回工具预算耗尽后仍允许使用的结束工具，保证任务可以按业务结果安全收敛。 */
    public List<ToolCallback> getTerminalTools() {
        return List.of(callback(RECORD_FINAL_REASON, "在证据门禁通过后记录最终原因", finalReasonSchema()),
            callback(SUBMIT_TASK_OUTCOME, "结束当前任务但不提交最终原因", taskOutcomeSchema()));
    }

    /** 判断工具是否由 Agent 内部处理，避免把内部状态重复登记为外部工具证据。 */
    public boolean isInternalTool(String toolName) {
        return RECORD_POSSIBLE_RESON.equals(toolName) || UPDATE_POSSIBLE_REASON_STATUS.equals(toolName)
            || RECORD_FINAL_REASON.equals(toolName) || SUBMIT_TASK_OUTCOME.equals(toolName);
    }

    /** 执行内部证据工具，并把处理结果统一转换为模型可以读取的工具结果。 */
    public Mono<ToolExecutionResult> runTool(String taskId, String executorId, long executionVersion,
        int modelRound, PreparedToolExecution execution) {
        AssistantMessage.ToolCall call = execution.toolCall();
        return parseArguments(execution.argumentsJson())
            .flatMap(arguments -> switch (call.name()) {
                case RECORD_POSSIBLE_RESON -> evidenceLoopService.recordPossibleReson(taskId, executorId,
                    executionVersion, modelRound, arguments);
                case UPDATE_POSSIBLE_REASON_STATUS ->
                    evidenceLoopService.updatePossibleReasonStatus(taskId, executorId, executionVersion,
                        modelRound, arguments);
                case RECORD_FINAL_REASON -> evidenceLoopService.recordFinalReason(taskId, executorId,
                    executionVersion, arguments);
                case SUBMIT_TASK_OUTCOME -> Mono.just(submitTaskOutcome(arguments));
                default -> Mono.error(new IllegalArgumentException("未知内部工具"));
            })
            .map(result -> createToolResult(call, execution, result))
            .onErrorResume(exception -> Mono.just(createToolFailure(call, execution, exception)));
    }

    /** 同步执行内部证据工具，供普通 Agent 主循环调用。 */
    public ToolExecutionResult runToolSync(String taskId, String executorId, long executionVersion,
        int modelRound, PreparedToolExecution execution) {
        AssistantMessage.ToolCall call = execution.toolCall();
        try {
            JsonNode arguments = objectMapper.readTree(execution.argumentsJson() == null
                ? "{}" : execution.argumentsJson());
            JsonNode result = switch (call.name()) {
                case RECORD_POSSIBLE_RESON -> evidenceLoopService.recordPossibleResonSync(taskId, executorId,
                    executionVersion, modelRound, arguments);
                case UPDATE_POSSIBLE_REASON_STATUS -> evidenceLoopService.updatePossibleReasonStatusSync(taskId,
                    executorId, executionVersion, modelRound, arguments);
                case RECORD_FINAL_REASON -> evidenceLoopService.recordFinalReasonSync(taskId, executorId,
                    executionVersion, arguments);
                case SUBMIT_TASK_OUTCOME -> submitTaskOutcome(arguments);
                default -> throw new IllegalArgumentException("未知内部工具");
            };
            return createToolResult(call, execution, result);
        } catch (Exception exception) {
            return createToolFailure(call, execution, exception);
        }
    }

    /** 根据业务接受状态生成工具终态，避免 accepted=false 被模型误认为执行成功。 */
    private ToolExecutionResult createToolResult(AssistantMessage.ToolCall call,
        PreparedToolExecution execution, JsonNode result) {
        String description = result.path("description").asText("内部工具已处理请求");
        if (!result.path("accepted").asBoolean(false)) {
            return ToolExecutionResult.remoteFailure(call.id(), call.name(), ToolResultStatus.REJECTED,
                description, ToolErrorType.INVALID_ARGUMENTS, 1)
                .withCallDetails(execution.argumentsJson(), 0);
        }
        return ToolExecutionResult.success(call.id(), call.name(), ToolResultStatus.SUCCESS,
            description, result, 1).withCallDetails(execution.argumentsJson(), 0);
    }

    /**
     * 提交不解决 Problem 的任务结果。
     * 执行步骤：1、校验结果枚举；2、禁止绕过最终原因工具提交 RESOLVED；
     * 3、需要用户确认时校验问题文本；4、返回 Harness 可识别的结束许可。
     */
    private ObjectNode submitTaskOutcome(JsonNode arguments) {
        String outcomeValue = requiredText(arguments, "outcome");
        TaskOutcome outcome;
        try {
            outcome = TaskOutcome.valueOf(outcomeValue);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("outcome 不是合法任务结果", exception);
        }
        if (outcome == TaskOutcome.RESOLVED) {
            throw new IllegalArgumentException("RESOLVED 只能通过 recordFinalReason 提交");
        }
        String reason = requiredText(arguments, "reason");
        ObjectNode result = objectMapper.createObjectNode();
        result.put("accepted", true);
        result.put("description", "任务结果已接受");
        result.put("outcome", outcome.name());
        result.put("reason", reason);
        if (outcome == TaskOutcome.NEED_USER_CONFIRMATION) {
            String question = requiredText(arguments, "question");
            result.put("question", question);
            result.set("waitingData", buildWaitingData(arguments, question));
        }
        return result;
    }

    /** 将确认问题固定写入等待数据，避免可选扩展字段缺失导致任务在持久化阶段失败。 */
    private ObjectNode buildWaitingData(JsonNode arguments, String question) {
        JsonNode waitingData = arguments.get("waitingData");
        ObjectNode normalized = waitingData != null && waitingData.isObject()
            ? (ObjectNode) waitingData.deepCopy() : objectMapper.createObjectNode();
        normalized.put("question", question);
        return normalized;
    }

    /** 读取必填文本参数，保证控制动作具备可审计原因。 */
    private String requiredText(JsonNode arguments, String name) {
        JsonNode value = arguments == null ? null : arguments.get(name);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException("缺少合法文本字段: " + name);
        }
        return value.asText().trim();
    }

    /** 把参数错误和系统故障分别转换为工具失败结果，避免模型误判内部动作成功。 */
    private ToolExecutionResult createToolFailure(AssistantMessage.ToolCall call,
        PreparedToolExecution execution, Throwable exception) {
        if (exception instanceof IllegalArgumentException) {
            return ToolExecutionResult.remoteFailure(call.id(), call.name(), ToolResultStatus.REJECTED,
                exception.getMessage(), ToolErrorType.INVALID_ARGUMENTS, 0)
                .withCallDetails(execution.argumentsJson(), 0);
        }
        return ToolExecutionResult.error(call.id(), call.name(), ToolErrorType.UNKNOWN, false, 0)
            .withCallDetails(execution.argumentsJson(), 0);
    }

    private Mono<JsonNode> parseArguments(String arguments) {
        try {
            return Mono.just(objectMapper.readTree(arguments == null ? "{}" : arguments));
        } catch (JacksonException exception) {
            return Mono.error(new IllegalArgumentException("控制工具参数不是合法 JSON", exception));
        }
    }

    private ToolCallback callback(String name, String description, String schema) {
        ToolDefinition definition = ToolDefinition.builder().name(name).description(description)
            .inputSchema(schema).build();
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return definition;
            }

            @Override
            public String call(String arguments) {
                throw new UnsupportedOperationException("内部工具必须由 Agent 异步执行");
            }

            @Override
            public String call(String arguments, ToolContext toolContext) {
                throw new UnsupportedOperationException("内部工具必须由 Agent 异步执行");
            }
        };
    }

    private String possibleReasonSchema() {
        return """
            {"type":"object","required":["reason","whyPossible"],"properties":{
            "reason":{"type":"string"},"whyPossible":{"type":"string"},
            "supportConditions":{"type":"array","items":{"type":"string"}},
            "excludeConditions":{"type":"array","items":{"type":"string"}}}}
            """.replaceAll("\\s+", "");
    }

    private String updateReasonSchema() {
        return """
            {"type":"object","required":["reasonId","evidenceIds","relation","relationReason"],"properties":{
            "reasonId":{"type":"integer"},"evidenceIds":{"type":"array","items":{"type":"integer"}},
            "relation":{"type":"string","enum":["SUPPORT","EXCLUDE","UNCLEAR"]},
            "relationReason":{"type":"string"},"nextAction":{"type":"string"}}}
            """.replaceAll("\\s+", "");
    }

    private String finalReasonSchema() {
        return """
            {"type":"object","required":["mainReasonId","evidenceIds","confidence"],"properties":{
            "mainReasonId":{"type":"integer"},"relatedReasonIds":{"type":"array","items":{"type":"integer"}},
            "evidenceIds":{"type":"array","items":{"type":"integer"}},
            "confidence":{"type":"string","enum":["CONFIRMED","HIGH_CONFIDENCE","POSSIBLE","UNKNOWN"]},
            "unconfirmedItems":{"type":"array","items":{"type":"string"}},"nextStep":{"type":"string"}}}
            """.replaceAll("\\s+", "");
    }

    private String taskOutcomeSchema() {
        return """
            {"type":"object","required":["outcome","reason"],"properties":{
            "outcome":{"type":"string","enum":["CONTINUE","NEED_USER_CONFIRMATION","NO_CONCLUSION"]},
            "reason":{"type":"string"},"question":{"type":"string"},
            "waitingData":{"type":"object","additionalProperties":true}}}
            """.replaceAll("\\s+", "");
    }
}
