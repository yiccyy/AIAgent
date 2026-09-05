package com.aiagent.agent.tool.api;

import java.util.Map;

/** 工具适配器暴露给 Harness 的最小调用边界。 */
public interface ToolInvocationTarget {

    /** 使用已经通过校验的 JSON 参数调用外部工具。 */
    String invoke(String argumentsJson, Map<String, Object> context);
}
