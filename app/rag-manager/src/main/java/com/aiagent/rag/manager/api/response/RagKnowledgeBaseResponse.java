package com.aiagent.rag.manager.api.response;

import lombok.Getter;

/** 管理后台可选择的知识库摘要。 */
@Getter
public class RagKnowledgeBaseResponse {

    /** 知识库逻辑标识。 */
    private String knowledgeBaseId;
    /** 当前知识库中的文档数量。 */
    private long documentCount;
}
