package com.aiagent.mcp.config.tool;

/** 代码读取在服务端时限内没有完成。 */
public class CodeReadTimeoutException extends RuntimeException {

    public CodeReadTimeoutException(String message, Throwable cause) {
        super(message, cause);
    }
}
