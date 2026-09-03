package com.aiagent.rag.service.model;

import java.util.List;
import java.util.Map;
import lombok.Getter;

/**
 * ES 初步召回后的内部候选结果。
 */
@Getter
public class RetrievedChunk {

    private final String chunkId;
    /** 原始文档稳定标识，服务说明知识库中固定等于 appId。 */
    private final String documentId;
    /** 原始文档版本，用于定位结果审计和知识更新追踪。 */
    private final int documentVersion;
    private final String title;
    private final String content;
    private final String retrievalContent;
    private final String source;
    private final List<String> headingPath;
    private final Map<String, Object> location;
    private final double score;

    public RetrievedChunk(String chunkId, String documentId, int documentVersion, String title, String content,
        String retrievalContent, String source, List<String> headingPath, Map<String, Object> location,
        double score) {
        this.chunkId = chunkId;
        this.documentId = documentId;
        this.documentVersion = documentVersion;
        this.title = title;
        this.content = content;
        this.retrievalContent = retrievalContent;
        this.source = source;
        this.headingPath = List.copyOf(headingPath);
        this.location = Map.copyOf(location);
        this.score = score;
    }

    /** 兼容普通知识检索测试；生产检索结果必须使用包含文档标识的构造方法。 */
    public RetrievedChunk(String chunkId, String title, String content, String retrievalContent, String source,
        List<String> headingPath, Map<String, Object> location, double score) {
        this(chunkId, "", 0, title, content, retrievalContent, source, headingPath, location, score);
    }

    public RetrievedChunk withScore(double newScore) {
        return new RetrievedChunk(chunkId, documentId, documentVersion, title, content, retrievalContent,
            source, headingPath, location, newScore);
    }
}
