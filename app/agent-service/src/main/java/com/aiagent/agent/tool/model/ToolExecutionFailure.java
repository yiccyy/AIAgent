package com.aiagent.agent.tool.model;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.experimental.Accessors;

/**
 * 工具异常归一化后的安全错误信息。
 */
@Getter
@Accessors(fluent = true)
@AllArgsConstructor
public final class ToolExecutionFailure {

    /** Harness 归一化后的内部错误类型。 */
    private final ToolErrorType errorType;
    /** 当前错误是否允许在本次工具调用内重试。 */
    private final boolean retryable;
    /** 供日志和内部诊断使用的清理后信息。 */
    private final String message;
}
