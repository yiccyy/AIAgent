package com.aiagent.mcp.tool.request;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

/** Python 沙箱执行工具请求；幂等键由 Harness 元数据提供，不允许模型填写。 */
@Getter
@Setter
public class ExecutePythonScriptToolRequest {

    @Schema(description = "需要在隔离沙箱内执行的 Python 代码", minLength = 1, maxLength = 32768,
        requiredMode = Schema.RequiredMode.REQUIRED)
    private String sourceCode;

    @Schema(description = "脚本执行超时秒数，范围为 1 到 30", minimum = "1", maximum = "30",
        defaultValue = "10", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private Integer timeoutSeconds = 10;
}
