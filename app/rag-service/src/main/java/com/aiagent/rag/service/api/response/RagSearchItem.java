package com.aiagent.rag.service.api.response;

import java.util.List;
import java.util.Map;
import lombok.Getter;

/**
 * RAG 测试检索结果项。
 */
@Getter
public class RagSearchItem {

    /** 知识片段标题。 */
    private String title;
    /** 原始文档稳定标识，禁止模型从正文中再次推断。 */
    private String documentId;
    /** 原始文档版本，用于结果审计。 */
    private int documentVersion;
    /** 知识片段正文。 */
    private String content;
    /** 可追溯的文档来源路径。 */
    private String source;
    /** 向量或文档切片的稳定标识。 */
    private String chunkId;
    /** 检索相关性分数。 */
    private double score;
    /** 章节路径，帮助模型理解 Chunk 的文档上下文。 */
    private List<String> headingPath;
    /** 原文定位信息，用于回答引用和回溯。 */
    private Map<String, Object> location;

    public RagSearchItem() {
    }

    public RagSearchItem(String title, String content, String source, String chunkId, double score) {
        this(title, "", 0, content, source, chunkId, score, List.of(), Map.of());
    }

    public RagSearchItem(String title, String content, String source, String chunkId, double score,
        List<String> headingPath, Map<String, Object> location) {
        this(title, "", 0, content, source, chunkId, score, headingPath, location);
    }

    /** 创建带原始文档身份的检索结果，供领域检索稳定返回 appId。 */
    public RagSearchItem(String title, String documentId, int documentVersion, String content, String source,
        String chunkId, double score, List<String> headingPath, Map<String, Object> location) {
        this.title = title;
        this.documentId = documentId;
        this.documentVersion = documentVersion;
        this.content = content;
        this.source = source;
        this.chunkId = chunkId;
        this.score = score;
        this.headingPath = List.copyOf(headingPath);
        this.location = Map.copyOf(location);
    }

}
