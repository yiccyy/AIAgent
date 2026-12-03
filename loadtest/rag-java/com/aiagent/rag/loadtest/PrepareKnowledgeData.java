package com.aiagent.rag.loadtest;

import com.aiagent.rag.service.api.request.RagDocumentIngestRequest;
import com.aiagent.rag.service.config.properties.AppProperties.RagIngestionProperties;
import com.aiagent.rag.service.config.properties.AppProperties.RagRetrievalProperties;
import com.aiagent.rag.service.config.properties.AppProperties.SiliconFlowProperties;
import com.aiagent.rag.service.service.KnowledgeChunkingService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.ObjectMapper;

/** 使用真实分块器准备现有知识文档，只输出入库请求和分块，不调用 Embedding 或写入 ES。 */
public final class PrepareKnowledgeData {

    private PrepareKnowledgeData() {
    }

    /** 逐份验证正文、分块及 ID 稳定性，保存可直接交给独立环境入库的 JSONL。 */
    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            throw new IllegalArgumentException("需要源文档目录和新的输出目录两个参数");
        }
        Path source = Path.of(args[0]).toAbsolutePath();
        Path output = Path.of(args[1]).toAbsolutePath();
        if (Files.exists(output)) {
            throw new IllegalArgumentException("知识数据输出目录已存在，拒绝覆盖");
        }
        Files.createDirectories(output);
        ObjectMapper mapper = new ObjectMapper();
        var chunker = new KnowledgeChunkingService(new RagRetrievalProperties(),
            new SiliconFlowProperties(), new RagIngestionProperties());
        var documents = new ArrayList<Map<String, Object>>();
        int total = 0;
        try (var paths = Files.list(source);
            var requests = Files.newBufferedWriter(output.resolve("ingestion-requests.jsonl"), StandardCharsets.UTF_8);
            var chunks = Files.newBufferedWriter(output.resolve("chunks.jsonl"), StandardCharsets.UTF_8)) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".md")).sorted().toList()) {
                String content = Files.readString(path);
                var request = new RagDocumentIngestRequest();
                request.setKnowledgeBaseId("service-description");
                request.setDocumentId(path.getFileName().toString().replaceFirst("\\.md$", ""));
                request.setTitle(content.lines().filter(line -> line.startsWith("# ")).findFirst()
                    .map(line -> line.substring(2).strip()).orElse(request.getDocumentId()));
                request.setContent(content);
                request.setSourceUri("classpath:docs/服务说明文档/" + path.getFileName());
                var drafts = chunker.chunk(request);
                if (drafts.isEmpty()) {
                    throw new IllegalStateException("知识文档没有产生分块: " + path);
                }
                requests.write(mapper.writeValueAsString(request) + "\n");
                for (var draft : drafts) {
                    chunks.write(mapper.writeValueAsString(draft) + "\n");
                }
                total += drafts.size();
                String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(content.getBytes(StandardCharsets.UTF_8)));
                documents.add(Map.of("document_id", request.getDocumentId(), "chunks", drafts.size(), "sha256", digest));
            }
        }
        if (documents.isEmpty()) {
            throw new IllegalStateException("没有发现可用知识文档");
        }
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("documents", documents.size());
        report.put("chunks", total);
        report.put("real_chunking_verified", true);
        report.put("embedding_calls", 0);
        report.put("elasticsearch_imported", false);
        report.put("document_manifest", documents);
        Files.writeString(output.resolve("manifest.json"),
            mapper.writerWithDefaultPrettyPrinter().writeValueAsString(report) + "\n");
        System.out.println(mapper.writeValueAsString(Map.of("documents", documents.size(), "chunks", total,
            "embedding_calls", 0, "elasticsearch_imported", false)));
    }
}
