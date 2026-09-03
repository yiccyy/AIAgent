package com.aiagent.rag.manager.api.response;

import java.util.List;
import java.util.Map;
import lombok.Getter;

/** 管理端 Chunk 预览响应。 */
@Getter
public class RagChunkResponse {

    private String chunkId;
    private String title;
    private String content;
    private String retrievalContent;
    private String source;
    private List<String> headingPath;
    private Map<String, Object> location;
}
