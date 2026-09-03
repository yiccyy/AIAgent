package com.aiagent.mcp.tool.request;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

/** RAG 知识检索工具请求。 */
@Getter
@Setter
public class RagSearchToolRequest {

    @Schema(description = "要检索的自然语言问题", minLength = 1, maxLength = 2000,
        requiredMode = Schema.RequiredMode.REQUIRED)
    private String query;

    @Schema(description = "目标知识库的逻辑标识，用于选择和隔离检索范围",
        minLength = 1, maxLength = 128,
        requiredMode = Schema.RequiredMode.REQUIRED)
    private String knowledgeBaseId;

    @Schema(description = "最多返回的知识片段数量", minimum = "1", maximum = "3", defaultValue = "3",
        requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private Integer topK = 3;
}
