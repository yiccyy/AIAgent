package com.aiagent.rag.service.service;

import com.aiagent.rag.service.config.properties.AppProperties.RagIngestionProperties;
import com.aiagent.rag.service.config.properties.AppProperties.RagRetrievalProperties;
import com.aiagent.rag.service.config.properties.AppProperties.SiliconFlowProperties;
import com.aiagent.rag.service.api.request.RagDocumentIngestRequest;
import com.aiagent.rag.service.exception.RagDocumentLimitExceededException;
import com.aiagent.rag.service.model.KnowledgeChunkDraft;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * 结构感知、递归切分并带固定窗口兜底的知识分块服务。
 */
@Service
public class KnowledgeChunkingService {

    static final String STRATEGY_VERSION = "structure-recursive-v1";
    private static final Pattern HEADING_PATTERN = Pattern.compile("^(#{1,6})\\s+(.+?)\\s*$");
    private static final Pattern SEARCH_TERM_PATTERN = Pattern.compile(
        "(?<![\\p{L}\\p{N}])(?:[A-Za-z][A-Za-z0-9_./:-]{1,}|\\d{2,})(?![\\p{L}\\p{N}])");

    private final RagRetrievalProperties retrievalProperties;
    private final SiliconFlowProperties siliconFlowProperties;
    private final RagIngestionProperties ingestionProperties;
    private final TokenBudgetEstimator tokenEstimator = new TokenBudgetEstimator();

    public KnowledgeChunkingService(RagRetrievalProperties retrievalProperties,
        SiliconFlowProperties siliconFlowProperties, RagIngestionProperties ingestionProperties) {
        this.retrievalProperties = retrievalProperties;
        this.siliconFlowProperties = siliconFlowProperties;
        this.ingestionProperties = ingestionProperties;
    }

    /** 将原始文档切分为带章节、位置和检索词的分片，为向量化和引用回溯提供输入。
     *
     * 执行步骤：1、解析标题和自然段；2、递归处理超长结构单元；3、合并过小片段；
     * 4、补充检索上下文、位置、精确词和稳定哈希。
     */
    public List<KnowledgeChunkDraft> chunk(RagDocumentIngestRequest request) {
        validateRequest(request);
        List<Unit> units = parseUnits(request.getContent());
        List<Unit> splitUnits = new ArrayList<>();
        for (Unit unit : units) {
            splitUnit(unit, request, splitUnits);
        }
        List<Unit> mergedUnits = mergeSmallUnits(splitUnits, request);
        List<KnowledgeChunkDraft> drafts = buildDrafts(request, mergedUnits);
        if (drafts.size() > ingestionProperties.getMaxChunkCount()) {
            throw new RagDocumentLimitExceededException("文档分块数量超过允许的上限");
        }
        return drafts;
    }

    private void splitUnit(Unit unit, RagDocumentIngestRequest request, List<Unit> result) {
        if (fits(unit.content(), unit.headingPath(), request)) {
            result.add(unit);
            return;
        }
        List<Unit> lineUnits = splitByLines(unit, request);
        if (lineUnits.size() > 1) {
            for (Unit lineUnit : lineUnits) {
                splitUnit(lineUnit, request, result);
            }
            return;
        }
        result.addAll(splitByFixedWindow(unit, request));
    }

    private List<Unit> splitByLines(Unit unit, RagDocumentIngestRequest request) {
        String[] lines = unit.content().split("\\R", -1);
        List<Unit> result = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int currentStart = unit.lineStart();
        int lineNumber = unit.lineStart();
        for (String line : lines) {
            String candidate = current.isEmpty() ? line : current + "\n" + line;
            if (!current.isEmpty() && !fits(candidate, unit.headingPath(), request)) {
                result.add(new Unit(current.toString().strip(), unit.headingPath(), currentStart, lineNumber - 1));
                current.setLength(0);
                currentStart = lineNumber;
            }
            appendLine(current, line);
            lineNumber++;
        }
        if (!current.isEmpty()) {
            result.add(new Unit(current.toString().strip(), unit.headingPath(), currentStart, lineNumber - 1));
        }
        return result.isEmpty() ? List.of(unit) : List.copyOf(result);
    }

    private List<Unit> splitByFixedWindow(Unit unit, RagDocumentIngestRequest request) {
        int prefixTokens = tokenEstimator.estimate(prefix(request, unit.headingPath()));
        int window = Math.max(1, retrievalProperties.getMaxTokens() - prefixTokens);
        int overlap = Math.min(retrievalProperties.getOverlapTokens(), Math.max(0, window - 1));
        int total = tokenEstimator.codePointCount(unit.content());
        List<Unit> result = new ArrayList<>();
        int start = 0;
        while (start < total) {
            int end = Math.min(total, start + window);
            String content = tokenEstimator.sliceByCodePoint(unit.content(), start, end).strip();
            result.add(new Unit(content, unit.headingPath(), unit.lineStart(), unit.lineEnd()));
            if (end == total) {
                break;
            }
            start = Math.max(start + 1, end - overlap);
        }
        return List.copyOf(result);
    }

    private List<Unit> mergeSmallUnits(List<Unit> units, RagDocumentIngestRequest request) {
        List<Unit> result = new ArrayList<>();
        for (Unit unit : units) {
            if (!result.isEmpty() && result.get(result.size() - 1).headingPath().equals(unit.headingPath())) {
                Unit previous = result.get(result.size() - 1);
                String merged = previous.content() + "\n\n" + unit.content();
                if (tokenEstimator.estimate(buildRetrievalContent(request, merged, unit.headingPath()))
                    <= retrievalProperties.getTargetTokens()) {
                    result.set(result.size() - 1,
                        new Unit(merged, unit.headingPath(), previous.lineStart(), unit.lineEnd()));
                    continue;
                }
            }
            result.add(unit);
        }
        return List.copyOf(result);
    }

    private List<KnowledgeChunkDraft> buildDrafts(RagDocumentIngestRequest request, List<Unit> units) {
        List<KnowledgeChunkDraft> result = new ArrayList<>();
        for (int index = 0; index < units.size(); index++) {
            Unit unit = units.get(index);
            String contentHash = sha256(unit.content());
            String chunkId = sha256(request.getDocumentId() + ":" + request.getDocumentVersion() + ":"
                + index + ":" + contentHash).substring(0, 32);
            result.add(new KnowledgeChunkDraft(chunkId, request.getDocumentId(), request.getKnowledgeBaseId(),
                request.getDocumentVersion(), request.getTitle(), unit.content(),
                buildRetrievalContent(request, unit.content(), unit.headingPath()),
                unit.headingPath(), location(request, unit), extractSearchTerms(unit.content()), index,
                STRATEGY_VERSION, contentHash, siliconFlowProperties.getEmbeddingModel()));
        }
        return List.copyOf(result);
    }

    private List<Unit> parseUnits(String content) {
        String[] lines = content.split("\\R", -1);
        List<Unit> units = new ArrayList<>();
        List<String> headings = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int currentStart = 1;
        boolean inCodeFence = false;
        for (int index = 0; index < lines.length; index++) {
            String line = lines[index];
            Matcher matcher = HEADING_PATTERN.matcher(line);
            if (!inCodeFence && matcher.matches()) {
                flushUnit(units, current, headings, currentStart, index);
                updateHeadings(headings, matcher.group(1).length(), matcher.group(2));
                currentStart = index + 2;
                continue;
            }
            if (current.isEmpty()) {
                currentStart = index + 1;
            }
            appendLine(current, line);
            if (line.strip().startsWith("```") && !line.strip().equals("```")) {
                inCodeFence = true;
            } else if (line.strip().equals("```")) {
                inCodeFence = !inCodeFence;
            }
            if (!inCodeFence && line.isBlank()) {
                flushUnit(units, current, headings, currentStart, index + 1);
            }
        }
        flushUnit(units, current, headings, currentStart, lines.length);
        return units.isEmpty() ? List.of(new Unit(content.strip(), headings, 1, lines.length)) : List.copyOf(units);
    }

    private void flushUnit(List<Unit> units, StringBuilder current, List<String> headings,
        int start, int end) {
        String content = current.toString().strip();
        if (!content.isEmpty()) {
            units.add(new Unit(content, List.copyOf(headings), start, Math.max(start, end)));
        }
        current.setLength(0);
    }

    private void updateHeadings(List<String> headings, int level, String title) {
        while (headings.size() >= level) {
            headings.remove(headings.size() - 1);
        }
        headings.add(title);
    }

    private boolean fits(String content, List<String> headings, RagDocumentIngestRequest request) {
        return tokenEstimator.estimate(buildRetrievalContent(request, content, headings))
            <= retrievalProperties.getMaxTokens();
    }

    private String buildRetrievalContent(RagDocumentIngestRequest request, String content, List<String> headings) {
        return prefix(request, headings) + "\n\n正文：\n" + content;
    }

    private String prefix(RagDocumentIngestRequest request, List<String> headings) {
        String path = headings.isEmpty() ? "" : String.join(" > ", headings);
        return "文档：" + request.getTitle() + "\n章节：" + path;
    }

    private Map<String, Object> location(RagDocumentIngestRequest request, Unit unit) {
        Map<String, Object> location = new LinkedHashMap<>();
        if (request.getSourceUri() != null && !request.getSourceUri().isBlank()) {
            location.put("sourceUri", request.getSourceUri());
        }
        location.put("lineStart", unit.lineStart());
        location.put("lineEnd", unit.lineEnd());
        return location;
    }

    private List<String> extractSearchTerms(String content) {
        List<String> terms = new ArrayList<>();
        Matcher matcher = SEARCH_TERM_PATTERN.matcher(content);
        while (matcher.find()) {
            terms.add(matcher.group());
        }
        return terms.stream().distinct().toList();
    }

    private String appendLine(StringBuilder builder, String line) {
        if (!builder.isEmpty()) {
            builder.append('\n');
        }
        builder.append(line);
        return builder.toString();
    }

    private String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("JDK 缺少 SHA-256 算法", exception);
        }
    }

    private void validateRequest(RagDocumentIngestRequest request) {
        if (request == null || blank(request.getKnowledgeBaseId()) || blank(request.getDocumentId())
            || blank(request.getTitle()) || blank(request.getContent())) {
            throw new IllegalArgumentException("knowledgeBaseId、documentId、title、content 不能为空");
        }
        if (request.getDocumentVersion() < 1) {
            throw new IllegalArgumentException("documentVersion 必须大于 0");
        }
        long contentBytes = request.getContent().getBytes(StandardCharsets.UTF_8).length;
        if (contentBytes > ingestionProperties.getMaxContentSize().toBytes()) {
            throw new RagDocumentLimitExceededException("文档正文超过允许的大小限制");
        }
    }

    private boolean blank(String value) {
        return value == null || value.isBlank();
    }

    /** 结构单元及其原文行范围。 */
    private static class Unit {

        private final String content;
        private final List<String> headingPath;
        private final int lineStart;
        private final int lineEnd;

        private Unit(String content, List<String> headingPath, int lineStart, int lineEnd) {
            this.content = content;
            this.headingPath = List.copyOf(headingPath);
            this.lineStart = lineStart;
            this.lineEnd = lineEnd;
        }

        private String content() {
            return content;
        }

        private List<String> headingPath() {
            return headingPath;
        }

        private int lineStart() {
            return lineStart;
        }

        private int lineEnd() {
            return lineEnd;
        }
    }
}
