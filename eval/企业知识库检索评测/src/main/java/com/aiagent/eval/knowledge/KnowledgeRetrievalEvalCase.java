package com.aiagent.eval.knowledge;

import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** 一条企业知识库检索评测 Case，只保留检索评分所需的标注。 */
class KnowledgeRetrievalEvalCase {

    private final String benchmarkVersion;
    private final String caseId;
    private final String familyId;
    private final String split;
    private final String category;
    private final String query;
    private final List<String> expectedDocumentIds;
    private final List<ExpectedSection> relevanceJudgments;

    private KnowledgeRetrievalEvalCase(String benchmarkVersion, String caseId, String familyId, String split,
        String category, String query, List<String> expectedDocumentIds,
        List<ExpectedSection> relevanceJudgments) {
        this.benchmarkVersion = benchmarkVersion;
        this.caseId = caseId;
        this.familyId = familyId;
        this.split = split;
        this.category = category;
        this.query = query;
        this.expectedDocumentIds = List.copyOf(expectedDocumentIds);
        this.relevanceJudgments = List.copyOf(relevanceJudgments);
    }

    /**
     * 从 Python 评测集的 JSONL 行加载 Case。
     *
     * <p>为什么只解析评分字段：服务文档已经在 Java 服务本地入库，评测不应依赖或复制
     * Python 语料。</p>
     */
    static KnowledgeRetrievalEvalCase from(JsonNode node) {
        List<String> documents = new ArrayList<>();
        for (JsonNode item : requiredArray(node, "expected_doc_ids")) {
            documents.add(normalizeDocumentId(item.asText()));
        }
        List<ExpectedSection> judgments = new ArrayList<>();
        for (JsonNode item : requiredArray(node, "relevance_judgments")) {
            judgments.add(new ExpectedSection(
                normalizeDocumentId(requiredText(item, "document")),
                requiredText(item, "section"),
                item.path("grade").asInt(0)));
        }
        return new KnowledgeRetrievalEvalCase(
            requiredText(node, "benchmark_version"), requiredText(node, "case_id"),
            requiredText(node, "family_id"), requiredText(node, "split"),
            requiredText(node, "category"), requiredText(node, "query"), documents, judgments);
    }

    private static List<JsonNode> requiredArray(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isArray() || value.isEmpty()) {
            throw new IllegalArgumentException("字段必须是非空数组：" + field);
        }
        List<JsonNode> result = new ArrayList<>();
        value.forEach(result::add);
        return result;
    }

    private static String requiredText(JsonNode node, String field) {
        String value = node.path(field).asText("").trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("字段不能为空：" + field);
        }
        return value;
    }

    /** 统一使用带 .md 后缀的来源文件名，兼容不同版本标注。 */
    static String normalizeDocumentId(String documentId) {
        String value = documentId == null ? "" : documentId.trim();
        return value.endsWith(".md") ? value : value + ".md";
    }

    String getBenchmarkVersion() {
        return benchmarkVersion;
    }

    String getCaseId() {
        return caseId;
    }

    String getFamilyId() {
        return familyId;
    }

    String getSplit() {
        return split;
    }

    String getCategory() {
        return category;
    }

    String getQuery() {
        return query;
    }

    List<String> getExpectedDocumentIds() {
        return expectedDocumentIds;
    }

    List<ExpectedSection> getRelevanceJudgments() {
        return relevanceJudgments;
    }

    /** 章节级相关性标注。grade=3 表示必须召回的核心章节。 */
    static class ExpectedSection {

        private final String document;
        private final String section;
        private final int grade;

        ExpectedSection(String document, String section, int grade) {
            this.document = document;
            this.section = section;
            this.grade = grade;
        }

        String getDocument() {
            return document;
        }

        String getSection() {
            return section;
        }

        int getGrade() {
            return grade;
        }
    }
}
