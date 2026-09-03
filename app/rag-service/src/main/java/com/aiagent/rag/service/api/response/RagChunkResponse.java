package com.aiagent.rag.service.api.response;

import com.aiagent.rag.service.model.RetrievedChunk;

import java.util.List;
import java.util.Map;
import lombok.Getter;

/** 管理端 Chunk 预览响应。 */
@Getter
public class RagChunkResponse {

    private final String chunkId;
    private final String title;
    private final String content;
    private final String retrievalContent;
    private final String source;
    private final List<String> headingPath;
    private final Map<String, Object> location;

    private RagChunkResponse(RetrievedChunk chunk) {
        this.chunkId = chunk.getChunkId();
        this.title = chunk.getTitle();
        this.content = chunk.getContent();
        this.retrievalContent = chunk.getRetrievalContent();
        this.source = chunk.getSource();
        this.headingPath = chunk.getHeadingPath();
        this.location = chunk.getLocation();
    }

    public static RagChunkResponse from(RetrievedChunk chunk) {
        return new RagChunkResponse(chunk);
    }
}
