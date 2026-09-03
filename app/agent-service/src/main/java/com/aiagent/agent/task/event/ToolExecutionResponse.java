package com.aiagent.agent.task.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;

/**
 * 对外返回的工具执行摘要，不包含工具参数和原始输出。
 */
@Getter
@Builder
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ToolExecutionResponse {

    private final String toolCallId;
    private final String toolName;
    private final String displayName;
    private final String status;
    private final String summary;
    private final Long durationMillis;
    private final int evidenceCount;
    private final boolean success;
}
