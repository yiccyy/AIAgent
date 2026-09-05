package com.aiagent.eval.knowledge;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 按 Python 评测集的口径计算文档级和章节级检索指标。 */
class KnowledgeRetrievalEvalScorer {

    private KnowledgeRetrievalEvalScorer() {
    }

    /**
     * 评分单条服务响应。
     *
     * <p>执行步骤：1、解析返回 Chunk；2、按来源去重计算文档 Recall；3、用 grade=3 章节
     * 计算证据 Recall。</p>
     */
    static ScoreResult score(KnowledgeRetrievalEvalCase evalCase, JsonNode response, long latencyMs,
        ObjectMapper objectMapper) {
        if (response == null || !response.isObject() || !response.path("items").isArray()) {
            throw new IllegalArgumentException("接口响应必须包含 items 数组");
        }
        List<RetrievedHit> hits = parseHits(response.path("items"));
        double recallAt5 = documentRecall(evalCase, hits, 5);
        double evidenceRecallAt5 = evidenceRecall(evalCase, hits, 5);
        ObjectNode result = baseResult(evalCase, objectMapper);
        result.put("execution_status", "completed");
        result.set("retrieved", hitNodes(hits, objectMapper));
        result.put("hit_at_1", hitAt(evalCase, hits, 1));
        result.put("hit_at_5", hitAt(evalCase, hits, 5));
        result.put("recall_at_5", recallAt5);
        result.put("evidence_recall_at_5", evidenceRecallAt5);
        result.put("latency_ms", latencyMs);
        result.putNull("error");
        return new ScoreResult(result, recallAt5, evidenceRecallAt5, latencyMs, false);
    }

    /** 将单条调用异常转为可汇总的失败结果，避免一条 Case 中断整批评测。 */
    static ScoreResult failed(KnowledgeRetrievalEvalCase evalCase, long latencyMs, String error,
        ObjectMapper objectMapper) {
        ObjectNode result = baseResult(evalCase, objectMapper);
        result.put("execution_status", "case_failed");
        result.set("retrieved", objectMapper.createArrayNode());
        result.put("hit_at_1", 0.0D);
        result.put("hit_at_5", 0.0D);
        result.put("recall_at_5", 0.0D);
        result.put("evidence_recall_at_5", 0.0D);
        result.put("latency_ms", latencyMs);
        result.put("error", error);
        return new ScoreResult(result, 0.0D, 0.0D, latencyMs, true);
    }

    private static ObjectNode baseResult(KnowledgeRetrievalEvalCase evalCase, ObjectMapper objectMapper) {
        ObjectNode result = objectMapper.createObjectNode();
        result.put("case_id", evalCase.getCaseId());
        result.put("family_id", evalCase.getFamilyId());
        result.put("split", evalCase.getSplit());
        result.put("category", evalCase.getCategory());
        result.put("query", evalCase.getQuery());
        ArrayNode expectedDocuments = result.putArray("expected_doc_ids");
        evalCase.getExpectedDocumentIds().forEach(expectedDocuments::add);
        ArrayNode expectedSections = result.putArray("expected_sections");
        for (KnowledgeRetrievalEvalCase.ExpectedSection judgment : evalCase.getRelevanceJudgments()) {
            ObjectNode section = expectedSections.addObject();
            section.put("document", judgment.getDocument());
            section.put("section", judgment.getSection());
            section.put("grade", judgment.getGrade());
        }
        return result;
    }

    private static List<RetrievedHit> parseHits(JsonNode items) {
        List<RetrievedHit> hits = new ArrayList<>();
        int rank = 1;
        for (JsonNode item : items) {
            String documentId = KnowledgeRetrievalEvalCase.normalizeDocumentId(item.path("documentId").asText(""));
            String source = item.path("source").asText("");
            if (documentId.equals(".md")) {
                documentId = sourceDocumentId(source);
            }
            List<String> headings = new ArrayList<>();
            JsonNode headingPath = item.path("headingPath");
            if (headingPath.isArray()) {
                headingPath.forEach(value -> headings.add(value.asText()));
            }
            hits.add(new RetrievedHit(rank++, documentId, source, item.path("title").asText(""),
                item.path("score").asDouble(0.0D), headings, item.path("content").asText("")));
        }
        return hits;
    }

    private static String sourceDocumentId(String source) {
        String fileName = Path.of(source.isBlank() ? "unknown" : source).getFileName().toString();
        return KnowledgeRetrievalEvalCase.normalizeDocumentId(fileName);
    }

    private static ArrayNode hitNodes(List<RetrievedHit> hits, ObjectMapper objectMapper) {
        ArrayNode nodes = objectMapper.createArrayNode();
        for (RetrievedHit hit : hits) {
            ObjectNode node = nodes.addObject();
            node.put("rank", hit.rank);
            node.put("document_id", hit.documentId);
            node.put("source", hit.source);
            node.put("title", hit.title);
            node.put("score", hit.score);
            node.set("heading_path", objectMapper.valueToTree(hit.headingPath));
            node.put("content_preview", preview(hit.content));
        }
        return nodes;
    }

    private static String preview(String content) {
        return content.length() <= 320 ? content : content.substring(0, 320);
    }

    private static double hitAt(KnowledgeRetrievalEvalCase evalCase, List<RetrievedHit> hits, int k) {
        return documentRecall(evalCase, hits, k) > 0.0D ? 1.0D : 0.0D;
    }

    private static double documentRecall(KnowledgeRetrievalEvalCase evalCase, List<RetrievedHit> hits, int k) {
        Set<String> expected = new HashSet<>(evalCase.getExpectedDocumentIds());
        Set<String> actual = new HashSet<>(uniqueDocuments(hits).stream().limit(k).toList());
        actual.retainAll(expected);
        return ratio(actual.size(), expected.size());
    }

    /** 只用 grade=3 的章节作为 Recall 分母，补充章节不应稀释核心证据召回率。 */
    private static double evidenceRecall(KnowledgeRetrievalEvalCase evalCase, List<RetrievedHit> hits, int k) {
        Set<String> required = requiredEvidence(evalCase);
        Set<String> matched = new HashSet<>();
        for (RetrievedHit hit : hits.stream().limit(k).toList()) {
            for (String evidence : required) {
                if (evidence.startsWith(hit.documentId + "#")
                    && hit.headingPath.contains(evidence.substring(hit.documentId.length() + 1))) {
                    matched.add(evidence);
                }
            }
        }
        return ratio(matched.size(), required.size());
    }

    private static Set<String> requiredEvidence(KnowledgeRetrievalEvalCase evalCase) {
        Set<String> required = new HashSet<>();
        for (KnowledgeRetrievalEvalCase.ExpectedSection judgment : evalCase.getRelevanceJudgments()) {
            if (judgment.getGrade() == 3) {
                required.add(judgment.getDocument() + "#" + judgment.getSection());
            }
        }
        return required;
    }

    private static List<String> uniqueDocuments(List<RetrievedHit> hits) {
        Set<String> unique = new LinkedHashSet<>();
        hits.forEach(hit -> unique.add(hit.documentId));
        return new ArrayList<>(unique);
    }

    private static double ratio(double numerator, double denominator) {
        return denominator == 0.0D ? 0.0D : numerator / denominator;
    }

    /** 单条检索返回的稳定审计字段。 */
    private static class RetrievedHit {

        private final int rank;
        private final String documentId;
        private final String source;
        private final String title;
        private final double score;
        private final List<String> headingPath;
        private final String content;

        private RetrievedHit(int rank, String documentId, String source, String title, double score,
            List<String> headingPath, String content) {
            this.rank = rank;
            this.documentId = documentId;
            this.source = source;
            this.title = title;
            this.score = score;
            this.headingPath = List.copyOf(headingPath);
            this.content = content;
        }
    }

    /** 单条 Case 的评分和报告结果。 */
    static class ScoreResult {

        final ObjectNode json;
        final double recallAt5;
        final double evidenceRecallAt5;
        final long latencyMs;
        final boolean failed;

        private ScoreResult(ObjectNode json, double recallAt5, double evidenceRecallAt5, long latencyMs,
            boolean failed) {
            this.json = json;
            this.recallAt5 = recallAt5;
            this.evidenceRecallAt5 = evidenceRecallAt5;
            this.latencyMs = latencyMs;
            this.failed = failed;
        }
    }
}
