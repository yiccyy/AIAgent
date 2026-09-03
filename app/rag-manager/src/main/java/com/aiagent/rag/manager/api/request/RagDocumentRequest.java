package com.aiagent.rag.manager.api.request;

import lombok.Getter;
import lombok.Setter;

/** 管理端文档新增和编辑请求。 */
@Getter
@Setter
public class RagDocumentRequest {

    private String knowledgeBaseId;
    private String documentId;
    private String title;
    private String content;
    private String sourceUri;
    private int documentVersion = 1;
}
