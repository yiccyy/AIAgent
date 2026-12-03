package com.aiagent.mcp.tool.request;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

/** 指定运行版本的代码文件片段读取请求。 */
@Getter
@Setter
public class ReadCodeFileToolRequest {

    @JsonProperty("app_id")
    @Schema(description = "日志所属服务的 appId", minLength = 1, maxLength = 160,
        requiredMode = Schema.RequiredMode.REQUIRED)
    private String appId;

    @JsonProperty("commit_id")
    @Schema(description = "发布查询返回的不可变 Git commitId", minLength = 40, maxLength = 64,
        requiredMode = Schema.RequiredMode.REQUIRED)
    private String commitId;

    @JsonProperty("file_path")
    @Schema(description = "search_code 返回的仓库内文件路径", minLength = 1, maxLength = 500,
        requiredMode = Schema.RequiredMode.REQUIRED)
    private String filePath;

    @JsonProperty("start_line")
    @Schema(description = "开始行号，从 1 开始", minimum = "1", defaultValue = "1",
        requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private Integer startLine = 1;

    @JsonProperty("end_line")
    @Schema(description = "结束行号，包含该行且单次最多读取 200 行", minimum = "1",
        requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private Integer endLine;
}
