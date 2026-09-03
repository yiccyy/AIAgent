package com.aiagent.rag.service.api.request;

import lombok.Getter;
import lombok.Setter;

/**
 * 知识文档入库请求，第一版支持文本和 Markdown 内容。
 */
@Getter
@Setter
public class RagDocumentIngestRequest {

    /** 知识库标识。 */
    private String knowledgeBaseId;
    /** 原始文档稳定标识。 */
    private String documentId;
    /** 文档标题。 */
    private String title;
    /** 原始文档正文。 */
    private String content;
    /** 原文地址或文件路径。 */
    private String sourceUri;
    /** 文档版本。 */
    private int documentVersion = 1;
}
