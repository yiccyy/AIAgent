package com.aiagent.eval.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 验证知识库评测的文档去重和核心章节评分口径。 */
class KnowledgeRetrievalEvalScorerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldScoreDocumentAndEvidenceRecallAtFive() throws Exception {
        KnowledgeRetrievalEvalCase evalCase = KnowledgeRetrievalEvalCase.from(objectMapper.readTree(
            "{\"benchmark_version\":\"v1\",\"case_id\":\"case-1\","
                + "\"family_id\":\"family-1\",\"split\":\"development\","
                + "\"category\":\"服务职责\",\"query\":\"服务做什么\","
                + "\"expected_doc_ids\":[\"doc-a\"],"
                + "\"relevance_judgments\":[{\"document\":\"doc-a.md\","
                + "\"section\":\"服务职责\",\"grade\":3}]}"));
        ObjectNode response = objectMapper.createObjectNode();
        ArrayNode items = response.putArray("items");
        addItem(items, "doc-b.md", "其他章节");
        addItem(items, "doc-a.md", "服务职责");
        addItem(items, "doc-a.md", "服务职责");

        KnowledgeRetrievalEvalScorer.ScoreResult result = KnowledgeRetrievalEvalScorer.score(
            evalCase, response, 12, objectMapper);

        assertEquals(1.0D, result.recallAt5);
        assertEquals(1.0D, result.evidenceRecallAt5);
    }

    /** 构造最小检索响应，验证重复 Chunk 不会重复增加文档召回。 */
    private void addItem(ArrayNode items, String documentId, String heading) {
        ObjectNode item = items.addObject();
        item.put("documentId", documentId);
        item.put("source", "docs/" + documentId);
        item.put("title", documentId);
        item.put("score", 1.0D);
        item.putArray("headingPath").add(heading);
        item.put("content", "测试内容");
    }
}
