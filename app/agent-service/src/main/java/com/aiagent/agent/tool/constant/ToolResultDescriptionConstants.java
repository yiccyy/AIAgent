package com.aiagent.agent.tool.constant;

import com.aiagent.agent.tool.model.ToolErrorType;

/**
 * Harness 生成的固定工具结果描述，避免同一种系统状态在不同调用点产生不同措辞。
 */
public final class ToolResultDescriptionConstants {

    public static final String SUCCESS = "工具执行成功";
    public static final String SUCCESS_NO_DATA = "工具执行成功，但没有查询到数据";
    public static final String TOOL_NOT_FOUND = "模型请求的工具当前不可用";
    public static final String INVALID_ARGUMENTS = "工具参数不符合要求";
    public static final String TIMEOUT = "工具查询响应超时，最终执行结果未知";
    public static final String RATE_LIMITED = "工具服务请求过于频繁";
    public static final String PERMISSION_DENIED = "当前没有权限执行该查询";
    /** 明确说明尚未执行，不将权限依赖故障描述为用户没有授权。 */
    public static final String PERMISSION_CHECK_UNAVAILABLE = "权限校验暂不可用，本次工具尚未执行";
    public static final String TEMPORARY_UNAVAILABLE = "工具服务暂时不可用";
    public static final String TRANSPORT_UNCERTAIN = "工具连接中断，最终执行结果无法确认";
    public static final String TOOL_EXECUTION_ERROR = "工具返回了业务或执行错误";
    public static final String EMPTY_RESULT = "工具没有返回有效结果";
    public static final String INVALID_RESULT = "工具返回结果不符合约定格式";
    public static final String RESULT_TOO_LARGE = "工具结果过大，请缩小查询范围后重试";
    public static final String DEPENDENCY_NOT_READY =
        "工具依赖的入口服务尚未定位，请基于定位结果在下一轮重新调用";
    public static final String EXECUTION_REJECTED = "工具执行资源暂时繁忙，本次调用尚未执行";
    public static final String CALL_LIMIT_EXCEEDED = "当前任务的工具调用次数已经达到上限";
    public static final String MODEL_RESPONSE_CALL_LIMIT_EXCEEDED =
        "单次模型响应请求的工具数量超过限制";
    public static final String REPEATED_CALL_LIMIT_EXCEEDED = "相同工具和参数的调用次数超过限制";
    public static final String TOOL_REGISTRY_UNAVAILABLE = "工具定义暂时不可用，"
        + "当前不能安全调用工具";
    public static final String UNKNOWN = "工具执行发生未知错误，最终结果无法确认";
    public static final String RETRY_INTERRUPTED = "工具重试被中断";

    private ToolResultDescriptionConstants() {
    }

    /** 1、接收内部错误类型；2、映射为稳定且不泄露实现细节的模型描述。 */
    public static String fromErrorType(ToolErrorType errorType) {
        return switch (errorType) {
            case TOOL_NOT_FOUND -> TOOL_NOT_FOUND;
            case INVALID_ARGUMENTS -> INVALID_ARGUMENTS;
            case TIMEOUT -> TIMEOUT;
            case RATE_LIMITED -> RATE_LIMITED;
            case PERMISSION_DENIED -> PERMISSION_DENIED;
            case PERMISSION_CHECK_UNAVAILABLE -> PERMISSION_CHECK_UNAVAILABLE;
            case TEMPORARY_UNAVAILABLE -> TEMPORARY_UNAVAILABLE;
            case TRANSPORT_UNCERTAIN -> TRANSPORT_UNCERTAIN;
            case TOOL_EXECUTION_ERROR -> TOOL_EXECUTION_ERROR;
            case EMPTY_RESULT -> EMPTY_RESULT;
            case INVALID_RESULT -> INVALID_RESULT;
            case RESULT_TOO_LARGE -> RESULT_TOO_LARGE;
            case DEPENDENCY_NOT_READY -> DEPENDENCY_NOT_READY;
            case EXECUTION_REJECTED -> EXECUTION_REJECTED;
            case CALL_LIMIT_EXCEEDED -> CALL_LIMIT_EXCEEDED;
            case MODEL_RESPONSE_CALL_LIMIT_EXCEEDED -> MODEL_RESPONSE_CALL_LIMIT_EXCEEDED;
            case REPEATED_CALL_LIMIT_EXCEEDED -> REPEATED_CALL_LIMIT_EXCEEDED;
            case TOOL_REGISTRY_UNAVAILABLE -> TOOL_REGISTRY_UNAVAILABLE;
            case UNKNOWN -> UNKNOWN;
        };
    }
}
