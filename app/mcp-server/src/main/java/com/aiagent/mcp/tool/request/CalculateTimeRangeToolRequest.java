package com.aiagent.mcp.tool.request;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

/** 时间范围计算工具请求。 */
@Getter
@Setter
public class CalculateTimeRangeToolRequest {

    @Schema(description = "从结束时间向前回溯的分钟数，最大七天", minimum = "1", maximum = "10080",
        requiredMode = Schema.RequiredMode.REQUIRED)
    private Integer lookbackMinutes;

    @Schema(description = "可选结束时间，必须包含 UTC 偏移量；未传时使用服务端当前时间",
        format = "date-time",
        requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String endTime;

    @Schema(description = "结果使用的 IANA 时区名称", minLength = 1, maxLength = 64,
        defaultValue = "Asia/Shanghai", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String timeZone = "Asia/Shanghai";
}
