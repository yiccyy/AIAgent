package com.aiagent.mcp.client.model;

import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

/** MCP 客户端读取的沙箱任务状态。 */
@Getter
@Setter
public class SandboxExecutionResponse {

    private String executionId;
    private String status;
    private Integer exitCode;
    private String standardOutput;
    private String standardError;
    private String failureReason;
    private Instant createdAt;
    private Instant startedAt;
    private Instant finishedAt;

    /** 判断沙箱任务是否已经进入最终状态。 */
    public boolean isTerminal() {
        return status != null && !status.equals("PENDING") && !status.equals("RUNNING");
    }
}
