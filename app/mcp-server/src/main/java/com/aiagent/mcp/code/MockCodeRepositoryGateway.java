package com.aiagent.mcp.code;

import com.aiagent.mcp.code.model.CodeFileContent;
import com.aiagent.mcp.code.model.CodeSearchMatch;
import com.aiagent.mcp.code.model.CodeSearchResult;
import com.aiagent.mcp.code.model.CodeVersionInfo;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 从现有 MCP Mock 资源读取不可变代码快照，完整模拟生产代码平台读取契约。 */
@Component
@ConditionalOnProperty(prefix = "app.code-read", name = "mock-enabled", havingValue = "true",
    matchIfMissing = true)
public class MockCodeRepositoryGateway implements CodeRepositoryGateway {

    private static final String SNAPSHOT_MANIFEST = "mock/code_repository_snapshots.json";
    private static final int CONTEXT_LINE_COUNT = 2;

    private final Map<String, CodeVersionInfo> versionsByImage = new LinkedHashMap<>();
    private final Map<String, CodeSnapshot> snapshotsByCommit = new LinkedHashMap<>();

    public MockCodeRepositoryGateway(ObjectMapper objectMapper) {
        loadManifest(readJson(objectMapper, SNAPSHOT_MANIFEST));
    }

    @Override
    public Optional<CodeVersionInfo> findVersion(String appId, String imageVersion) {
        return Optional.ofNullable(versionsByImage.get(key(appId, imageVersion)));
    }

    /** 搜索步骤：1、校验提交归属；2、按路径筛选；3、返回有限命中并统计完整数量。 */
    @Override
    public CodeSearchResult search(String appId, String commitId, String query, String path,
        int maximumResults) {
        CodeSnapshot snapshot = requiredSnapshot(appId, commitId);
        List<CodeSearchMatch> matches = new ArrayList<>();
        int totalMatches = 0;
        for (Map.Entry<String, String> file : snapshot.files.entrySet()) {
            if (!matchesPath(file.getKey(), path)) {
                continue;
            }
            String[] lines = file.getValue().split("\\R", -1);
            for (int index = 0; index < lines.length; index++) {
                if (!containsIgnoreCase(lines[index], query)) {
                    continue;
                }
                totalMatches++;
                if (matches.size() < maximumResults) {
                    matches.add(toMatch(file.getKey(), lines, index));
                }
            }
        }
        return new CodeSearchResult(appId, snapshot.version.getRepositoryId(), commitId, query,
            totalMatches, totalMatches > matches.size(), matches);
    }

    @Override
    public CodeFileContent readFile(String appId, String commitId, String filePath, int startLine,
        int endLine, int maximumOutputBytes) {
        CodeSnapshot snapshot = requiredSnapshot(appId, commitId);
        String content = snapshot.files.get(filePath);
        if (content == null) {
            throw new IllegalArgumentException("指定提交版本中不存在该代码文件");
        }
        String[] lines = content.split("\\R", -1);
        if (startLine > lines.length) {
            throw new IllegalArgumentException("start_line 超出文件总行数");
        }
        int actualEndLine = Math.min(endLine, lines.length);
        String selected = String.join("\n", java.util.Arrays.copyOfRange(lines, startLine - 1, actualEndLine));
        TruncatedContent limited = truncateUtf8(selected, maximumOutputBytes);
        return new CodeFileContent(appId, snapshot.version.getRepositoryId(), commitId, filePath,
            startLine, actualEndLine, lines.length, limited.truncated, limited.content);
    }

    private void loadManifest(JsonNode root) {
        for (Map.Entry<String, JsonNode> repositoryEntry : root.properties()) {
            loadRepository(repositoryEntry.getKey(), repositoryEntry.getValue());
        }
    }

    /** 每个版本在启动时加载成只读快照，避免一次搜索期间读到变化中的 Mock 数据。 */
    private void loadRepository(String appId, JsonNode repository) {
        String repositoryId = requiredText(repository, "repositoryId");
        String repositoryUrl = requiredText(repository, "repositoryUrl");
        for (JsonNode versionNode : repository.path("versions")) {
            CodeVersionInfo version = new CodeVersionInfo(appId, repositoryId, repositoryUrl,
                requiredText(versionNode, "imageVersion"), requiredText(versionNode, "branch"),
                requiredText(versionNode, "commitId"));
            CodeSnapshot snapshot = new CodeSnapshot(version, loadFiles(versionNode.path("files")));
            putUnique(versionsByImage, key(appId, version.getImageVersion()), version);
            putUnique(snapshotsByCommit, key(appId, version.getCommitId()), snapshot);
        }
    }

    private Map<String, String> loadFiles(JsonNode files) {
        Map<String, String> result = new LinkedHashMap<>();
        for (JsonNode file : files) {
            String filePath = requiredText(file, "path");
            String resourcePath = requiredText(file, "resource");
            putUnique(result, filePath, readText(resourcePath));
        }
        return Map.copyOf(result);
    }

    private CodeSnapshot requiredSnapshot(String appId, String commitId) {
        CodeSnapshot snapshot = snapshotsByCommit.get(key(appId, commitId));
        if (snapshot == null) {
            throw new IllegalArgumentException("app_id 与 commit_id 不存在对应的代码快照");
        }
        return snapshot;
    }

    private CodeSearchMatch toMatch(String filePath, String[] lines, int index) {
        int beforeStart = Math.max(0, index - CONTEXT_LINE_COUNT);
        int afterEnd = Math.min(lines.length, index + CONTEXT_LINE_COUNT + 1);
        List<String> before = List.of(java.util.Arrays.copyOfRange(lines, beforeStart, index));
        List<String> after = List.of(java.util.Arrays.copyOfRange(lines, index + 1, afterEnd));
        return new CodeSearchMatch(filePath, index + 1, lines[index], before, after);
    }

    private boolean matchesPath(String filePath, String path) {
        return path == null || path.isBlank() || filePath.equals(path) || filePath.startsWith(path + "/");
    }

    private boolean containsIgnoreCase(String value, String query) {
        return value.toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT));
    }

    /** 按 UTF-8 字节截断，避免中文等多字节字符被截断成非法文本。 */
    private TruncatedContent truncateUtf8(String value, int maximumBytes) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maximumBytes) {
            return new TruncatedContent(value, false);
        }
        int end = maximumBytes;
        while (end > 0 && (bytes[end] & 0xC0) == 0x80) {
            end--;
        }
        return new TruncatedContent(new String(bytes, 0, end, StandardCharsets.UTF_8), true);
    }

    private JsonNode readJson(ObjectMapper objectMapper, String path) {
        try (InputStream input = new ClassPathResource(path).getInputStream()) {
            return objectMapper.readTree(input);
        } catch (IOException | JacksonException exception) {
            throw new IllegalStateException("读取代码仓库 Mock 清单失败: " + path, exception);
        }
    }

    private String readText(String path) {
        try (InputStream input = new ClassPathResource(path).getInputStream()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException("读取代码仓库 Mock 文件失败: " + path, exception);
        }
    }

    private String requiredText(JsonNode node, String field) {
        String value = node.path(field).asText("").trim();
        if (value.isBlank()) {
            throw new IllegalStateException("代码仓库 Mock 清单缺少字段: " + field);
        }
        return value;
    }

    private <T> void putUnique(Map<String, T> values, String key, T value) {
        if (values.putIfAbsent(key, value) != null) {
            throw new IllegalStateException("代码仓库 Mock 清单存在重复键: " + key);
        }
    }

    private String key(String first, String second) {
        return first + "\u0000" + second;
    }

    private static final class CodeSnapshot {
        private final CodeVersionInfo version;
        private final Map<String, String> files;

        private CodeSnapshot(CodeVersionInfo version, Map<String, String> files) {
            this.version = version;
            this.files = files;
        }
    }

    private static final class TruncatedContent {
        private final String content;
        private final boolean truncated;

        private TruncatedContent(String content, boolean truncated) {
            this.content = content;
            this.truncated = truncated;
        }
    }
}
