package com.aiagent.mcp.exception;

/**
 * MCP 调用方保存的工具定义与服务端本地定义不一致时抛出的异常。
 */
public class McpToolSchemaMismatchException extends IllegalStateException {

    public McpToolSchemaMismatchException(String toolName, String expectedHash, String actualHash) {
        super("MCP 工具定义不一致，toolName=" + toolName + "，expectedSchemaHash=" + expectedHash
            + "，actualSchemaHash=" + actualHash);
    }
}
