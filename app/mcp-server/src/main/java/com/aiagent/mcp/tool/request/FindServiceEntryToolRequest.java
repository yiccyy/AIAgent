package com.aiagent.mcp.tool.request;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

/** 入口服务定位工具请求。 */
@Getter
@Setter
public class FindServiceEntryToolRequest {

    @Schema(description = "要定位的主故障现象，只保留一个核心异常和业务动作",
        minLength = 1, maxLength = 2000,
        requiredMode = Schema.RequiredMode.REQUIRED)
    private String problemDescription;

    @ArraySchema(maxItems = 10,
        arraySchema = @Schema(description = "接口、错误码、业务标识等辅助判断线索"),
        schema = @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED),
        items = @Schema(minLength = 1, maxLength = 200))
    private List<String> clues = new ArrayList<>();
}
