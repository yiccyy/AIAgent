package com.aiagent.mcp.tool.service;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.Getter;

/** MCP 幂等执行返回的原始结果信封及协议错误标记。 */
@Getter
public class McpToolExecutionResult {

    private final Map<String, Object> envelope;
    private final boolean error;

    /** 复制并冻结结果信封的顶层字段，避免调用方修改协议状态。 */
    public McpToolExecutionResult(Map<String, Object> envelope, boolean error) {
        this.envelope = Collections.unmodifiableMap(new LinkedHashMap<>(envelope));
        this.error = error;
    }

}
