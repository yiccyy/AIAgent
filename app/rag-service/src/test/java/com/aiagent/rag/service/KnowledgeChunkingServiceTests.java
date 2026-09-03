package com.aiagent.rag.service;

import com.aiagent.rag.service.config.properties.AppProperties.RagIngestionProperties;
import com.aiagent.rag.service.config.properties.AppProperties.RagRetrievalProperties;
import com.aiagent.rag.service.config.properties.AppProperties.SiliconFlowProperties;
import com.aiagent.rag.service.api.request.RagDocumentIngestRequest;
import com.aiagent.rag.service.exception.RagDocumentLimitExceededException;
import com.aiagent.rag.service.model.KnowledgeChunkDraft;
import com.aiagent.rag.service.service.KnowledgeChunkingService;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证结构感知分块的标题上下文、长度兜底和稳定标识。
 */
class KnowledgeChunkingServiceTests {

    @Test
    void shouldKeepHeadingContextAndSplitLongContent() {
        RagRetrievalProperties properties = new RagRetrievalProperties();
        properties.setTargetTokens(40);
        properties.setMaxTokens(50);
        properties.setOverlapTokens(5);
        SiliconFlowProperties modelProperties = new SiliconFlowProperties();
        KnowledgeChunkingService service = new KnowledgeChunkingService(properties, modelProperties,
            new RagIngestionProperties());
        RagDocumentIngestRequest request = new RagDocumentIngestRequest();
        request.setKnowledgeBaseId("troubleshooting");
        request.setDocumentId("doc-001");
        request.setTitle("连接池排障");
        request.setSourceUri("docs/connection.md");
        request.setContent("## 连接池\n\n" + "数据库连接池异常处理步骤。".repeat(20));

        List<KnowledgeChunkDraft> chunks = service.chunk(request);

        assertThat(chunks).isNotEmpty();
        assertThat(chunks).allSatisfy(chunk -> {
            assertThat(chunk.getRetrievalContent()).contains("文档：连接池排障");
            assertThat(chunk.getHeadingPath()).containsExactly("连接池");
            assertThat(chunk.getContent()).isNotBlank();
            assertThat(chunk.getLocation()).containsEntry("sourceUri", "docs/connection.md");
        });
        assertThat(chunks.get(0).getChunkId()).isEqualTo(service.chunk(request).get(0).getChunkId());
    }

    @Test
    void shouldRejectContentLargerThanConfiguredLimit() {
        RagRetrievalProperties retrievalProperties = new RagRetrievalProperties();
        SiliconFlowProperties modelProperties = new SiliconFlowProperties();
        RagIngestionProperties ingestionProperties = new RagIngestionProperties();
        ingestionProperties.setMaxContentSize(DataSize.ofBytes(10));
        KnowledgeChunkingService service = new KnowledgeChunkingService(retrievalProperties, modelProperties,
            ingestionProperties);
        RagDocumentIngestRequest request = new RagDocumentIngestRequest();
        request.setKnowledgeBaseId("troubleshooting");
        request.setDocumentId("doc-oversized");
        request.setTitle("超大文档");
        request.setContent("正文超过限制");

        assertThatThrownBy(() -> service.chunk(request))
            .isInstanceOf(RagDocumentLimitExceededException.class);
    }
}
