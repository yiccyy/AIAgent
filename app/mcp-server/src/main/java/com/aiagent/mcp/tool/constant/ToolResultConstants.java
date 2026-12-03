package com.aiagent.mcp.tool.constant;

/**
 * MCP 工具输出协议常量，工具业务描述与 Harness 系统描述分开维护。
 */
public final class ToolResultConstants {

    public static final String SUCCESS = "SUCCESS";
    public static final String SUCCESS_NO_DATA = "SUCCESS_NO_DATA";
    public static final String REJECTED = "REJECTED";
    public static final String FAILED = "FAILED";
    public static final String UNKNOWN = "UNKNOWN";
    public static final String EXECUTION_SUCCEEDED = "工具执行成功";
    public static final String NO_DATA = "工具执行成功，但没有查询到数据";
    public static final String TOOL_DEFINITION_CHANGED = "工具定义不一致，本次调用未执行";
    public static final String EXECUTION_FAILED = "工具执行失败";
    public static final String RESULT_UNKNOWN = "工具最终执行结果无法确认";
    public static final String RESOURCE_BUSY = "工具执行资源暂时繁忙";
    public static final String INVALID_REQUEST = "工具请求不合法，本次调用未执行";

    private ToolResultConstants() {
    }
}
