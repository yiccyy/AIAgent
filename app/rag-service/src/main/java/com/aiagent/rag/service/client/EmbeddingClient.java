package com.aiagent.rag.service.client;

import java.util.List;

/**
 * Embedding 模型调用边界。
 */
public interface EmbeddingClient {

    /** 批量生成文本向量，返回顺序与输入顺序保持一致。 */
    List<List<Float>> embed(List<String> texts);
}
