package com.aiagent.mcp.tool.request;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

/** 指定运行版本的代码关键词搜索请求。 */
@Getter
@Setter
public class SearchCodeToolRequest {

    @JsonProperty("app_id")
    @Schema(description = "日志所属服务的 appId", minLength = 1, maxLength = 160,
        requiredMode = Schema.RequiredMode.REQUIRED)
    private String appId;

    @JsonProperty("commit_id")
    @Schema(description = "发布查询返回的不可变 Git commitId", minLength = 40, maxLength = 64,
        requiredMode = Schema.RequiredMode.REQUIRED)
    private String commitId;

    @Schema(description = "从日志或 Trace 中提取的稳定文本关键词，不支持正则表达式",
        minLength = 1, maxLength = 500, requiredMode = Schema.RequiredMode.REQUIRED)
    private String query;

    @Schema(description = "可选的仓库内相对目录或文件路径", maxLength = 500,
        requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String path;

    @JsonProperty("maximum_results")
    @Schema(description = "最大返回命中数量", minimum = "1", maximum = "50", defaultValue = "20",
        requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private Integer maximumResults = 20;
}
