package com.aiagent.agent.common.exception;

import lombok.Getter;

/**
 * Agent 业务异常，通过错误码统一映射接口响应。
 */
@Getter
public class AgentException extends RuntimeException {

    private final AgentErrorCode errorCode;

    /** 保存业务错误码和底层原因，供接口层安全映射响应并保留服务端诊断信息。 */
    private AgentException(AgentErrorCode errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }

    /** 构造请求参数错误，提示客户端修正输入而不是重试相同请求。 */
    public static AgentException invalidRequest(String message) {
        return new AgentException(AgentErrorCode.INVALID_REQUEST, message, null);
    }

    /** 构造身份认证失败异常，阻止未识别用户继续访问业务数据。 */
    public static AgentException unauthorized(String message) {
        return new AgentException(AgentErrorCode.UNAUTHORIZED, message, null);
    }

    /** 构造资源不存在异常，并避免通过错误信息泄露其他租户的数据存在性。 */
    public static AgentException notFound(String message) {
        return new AgentException(AgentErrorCode.NOT_FOUND, message, null);
    }

    /** 构造并发或状态冲突异常，提示调用方重新读取最新状态后再处理。 */
    public static AgentException conflict(String message) {
        return new AgentException(AgentErrorCode.CONFLICT, message, null);
    }

    /** 构造模型未按结果协议完成收口的失败，供任务展示层生成针对性摘要。 */
    public static AgentException modelProtocolFailure(String message) {
        return new AgentException(AgentErrorCode.MODEL_PROTOCOL_FAILURE, message, null);
    }

    /** 构造不暴露底层细节的外部依赖异常，供接口层返回安全错误。 */
    public static AgentException dependencyUnavailable(String message) {
        return new AgentException(AgentErrorCode.DEPENDENCY_UNAVAILABLE, message, null);
    }

    /** 构造携带底层原因的依赖异常，供服务端日志追踪真实故障。 */
    public static AgentException dependencyUnavailable(String message, Throwable cause) {
        return new AgentException(AgentErrorCode.DEPENDENCY_UNAVAILABLE, message, cause);
    }

    /** 构造工具预算耗尽异常，阻止模型继续调用工具并引导其完成最终回答。 */
    public static AgentException toolCallLimitExceeded(int maxToolCalls) {
        String message = "模型在工具调用达到 " + maxToolCalls + " 次上限后仍请求调用工具";
        return new AgentException(AgentErrorCode.TOOL_CALL_LIMIT_EXCEEDED, message, null);
    }
}
