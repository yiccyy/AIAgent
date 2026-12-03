package com.aiagent.mcp.client;

/** MCP 在等待预算内无法取得沙箱最终状态时抛出，由统一协议映射为 UNKNOWN。 */
public class SandboxExecutionTimeoutException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public SandboxExecutionTimeoutException() {
        super("等待沙箱执行结果超时");
    }
}
