package com.aiagent.agent.tool.model;

import com.aiagent.agent.tool.constant.ToolResultDescriptionConstants;

import lombok.Getter;
import java.util.List;
import tools.jackson.databind.JsonNode;

/**
 * Harness 内部使用的统一工具执行结果。
 *
 * <p>status、description、result 会发给模型，其余字段只用于审计、重试和问题定位。</p>
 */
@Getter
public class ToolExecutionResult {

    /** 模型原始调用标识，用于事件、数据库和工具响应一一关联。 */
    private final String toolCallId;
    /** 实际执行的工具名称。 */
    private final String toolName;
    /** 模型可见的五态执行结果。 */
    private final ToolResultStatus status;
    /** 模型可见的稳定描述，不承载内部异常堆栈。 */
    private final String description;
    /** 模型可见的结构化业务数据；失败和未知状态必须为空。 */
    private final JsonNode result;
    /** Harness 内部错误原因，用于重试、审计和生命周期映射。 */
    private final ToolErrorType errorType;
    /** 当前结果对应的错误是否允许继续重试。 */
    private final boolean retryable;
    /** 本次工具调用实际尝试次数。 */
    private final int attempts;
    /** 已通过前置校验的参数文本，仅供内部审计使用。 */
    private final String argumentsJson;
    /** 工具从开始执行到最终收敛的耗时。 */
    private final long durationMillis;
    /** 执行时使用的工具定义哈希。 */
    private String schemaHash;
    /** 本次成功工具结果自动登记的证据主键。 */
    private final List<Long> evidenceIds;
    /** 工具结果快照的 KV key，仅在快照已经可回读时提供给模型。 */
    private final String snapshotKey;

    /** 保存工具调用关联信息、统一状态和模型可见的安全内容。 */
    private ToolExecutionResult(String toolCallId, String toolName, ToolResultStatus status, String description,
        JsonNode result, ToolErrorType errorType, boolean retryable, int attempts, String argumentsJson,
        long durationMillis, List<Long> evidenceIds, String snapshotKey) {
        this.toolCallId = toolCallId;
        this.toolName = toolName;
        this.status = status;
        this.description = description;
        this.result = result;
        this.errorType = errorType;
        this.retryable = retryable;
        this.attempts = attempts;
        this.argumentsJson = argumentsJson;
        this.durationMillis = durationMillis;
        this.schemaHash = null;
        this.evidenceIds = evidenceIds == null ? List.of() : List.copyOf(evidenceIds);
        this.snapshotKey = snapshotKey;
    }

    /** 创建模型可见的成功工具结果，并保留实际远程调用尝试次数。 */
    public static ToolExecutionResult success(String toolCallId, String toolName, ToolResultStatus status,
        String description, JsonNode result, int attempts) {
        if (status != ToolResultStatus.SUCCESS && status != ToolResultStatus.SUCCESS_NO_DATA) {
            throw new IllegalArgumentException("成功结果只能使用 SUCCESS 或 SUCCESS_NO_DATA");
        }
        return new ToolExecutionResult(toolCallId, toolName, status, description, result, null, false,
            attempts, "{}", 0, List.of(), null);
    }

    /** 创建统一失败工具结果，并根据错误类型映射模型可见的终态。 */
    public static ToolExecutionResult error(String toolCallId, String toolName, ToolErrorType errorType,
        boolean retryable, int attempts) {
        ToolResultStatus status = mapErrorStatus(errorType);
        String description = ToolResultDescriptionConstants.fromErrorType(errorType);
        return new ToolExecutionResult(toolCallId, toolName, status, description, null, errorType,
            retryable, attempts, "{}", 0, List.of(), null);
    }

    /** 1、接收远端明确声明的失败状态；2、保留其安全描述并补充内部错误类型。 */
    public static ToolExecutionResult remoteFailure(String toolCallId, String toolName, ToolResultStatus status,
        String description, ToolErrorType errorType, int attempts) {
        if (status == ToolResultStatus.SUCCESS || status == ToolResultStatus.SUCCESS_NO_DATA) {
            throw new IllegalArgumentException("远端失败结果不能使用成功状态");
        }
        return new ToolExecutionResult(toolCallId, toolName, status, description, null, errorType,
            false, attempts, "{}", 0, List.of(), null);
    }

    /** 为工具结果补充已校验参数和耗时，供审计和问题定位使用。 */
    public ToolExecutionResult withCallDetails(String argumentsJson, long durationMillis) {
        String safeArguments = argumentsJson == null || argumentsJson.isBlank() ? "{}" : argumentsJson;
        ToolExecutionResult result = new ToolExecutionResult(toolCallId, toolName, status, description, this.result,
            errorType, retryable, attempts, safeArguments, Math.max(durationMillis, 0), evidenceIds, snapshotKey);
        result.schemaHash = schemaHash;
        return result;
    }

    /** 绑定本次工具调用使用的工具定义哈希，支持一致性审计和变更排查。 */
    public ToolExecutionResult withSchemaHash(String hash) {
        ToolExecutionResult result = new ToolExecutionResult(toolCallId, toolName, status, description, this.result,
            errorType, retryable, attempts, argumentsJson, durationMillis, evidenceIds, snapshotKey);
        result.schemaHash = hash;
        return result;
    }

    /** 1、保留工具结果；2、绑定 Harness 自动登记的证据主键。 */
    public ToolExecutionResult withEvidenceIds(List<Long> ids) {
        ToolExecutionResult result = new ToolExecutionResult(toolCallId, toolName, status, description, this.result,
            errorType, retryable, attempts, argumentsJson, durationMillis, ids, snapshotKey);
        result.schemaHash = schemaHash;
        return result;
    }

    /** 绑定工具结果快照 key，供模型决定是否调用只读回读工具。 */
    public ToolExecutionResult withSnapshotKey(String key) {
        ToolExecutionResult result = new ToolExecutionResult(toolCallId, toolName, status, description, this.result,
            errorType, retryable, attempts, argumentsJson, durationMillis, evidenceIds, key);
        result.schemaHash = schemaHash;
        return result;
    }

    /** 判断结果是否代表工具已经明确成功或明确无数据。 */
    public boolean isSuccess() {
        return status == ToolResultStatus.SUCCESS || status == ToolResultStatus.SUCCESS_NO_DATA;
    }

    /**
     * 根据错误发生阶段映射模型状态：未执行为拒绝，结果未知为 UNKNOWN，其余为失败。
     *
     * 映射步骤：1、执行前能够确认未开始的错误映射为拒绝；
     * 2、执行后无法确认结果的错误映射为未知；
     * 3、其余明确错误映射为失败。
     */
    private static ToolResultStatus mapErrorStatus(ToolErrorType errorType) {
        return switch (errorType) {
            case TOOL_NOT_FOUND, INVALID_ARGUMENTS, EXECUTION_REJECTED, CALL_LIMIT_EXCEEDED,
                MODEL_RESPONSE_CALL_LIMIT_EXCEEDED, REPEATED_CALL_LIMIT_EXCEEDED, RATE_LIMITED,
                PERMISSION_DENIED, PERMISSION_CHECK_UNAVAILABLE, DEPENDENCY_NOT_READY -> ToolResultStatus.REJECTED;
            case TIMEOUT, TRANSPORT_UNCERTAIN, UNKNOWN -> ToolResultStatus.UNKNOWN;
            default -> ToolResultStatus.FAILED;
        };
    }
}
