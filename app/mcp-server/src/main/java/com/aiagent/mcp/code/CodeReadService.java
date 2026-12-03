package com.aiagent.mcp.code;

import com.aiagent.mcp.code.model.CodeFileContent;
import com.aiagent.mcp.code.model.CodeSearchResult;
import com.aiagent.mcp.code.model.CodeVersionInfo;
import com.aiagent.mcp.config.properties.AppProperties.CodeReadProperties;
import com.aiagent.mcp.config.tool.CodeReadExecutor;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/** 代码读取应用服务，统一负责输入边界、提交归属校验和专用线程池调度。 */
@Service
public class CodeReadService {

    private static final Pattern APP_ID_PATTERN = Pattern.compile("[a-zA-Z0-9._-]{1,160}");
    private static final Pattern COMMIT_ID_PATTERN = Pattern.compile("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}");

    private final CodeRepositoryGateway repositoryGateway;
    private final CodeReadExecutor executor;
    private final CodeReadProperties properties;

    public CodeReadService(CodeRepositoryGateway repositoryGateway, CodeReadExecutor executor,
        CodeReadProperties properties) {
        this.repositoryGateway = repositoryGateway;
        this.executor = executor;
        this.properties = properties;
    }

    public Optional<CodeVersionInfo> findVersion(String appId, String imageVersion) {
        String normalizedAppId = normalizeAppId(appId);
        String normalizedImageVersion = requiredText(imageVersion, "imageVersion", 200);
        return executor.executeAndWait(() -> repositoryGateway.findVersion(
            normalizedAppId, normalizedImageVersion));
    }

    /**
     * 执行步骤：1、校验应用和提交；2、规范可选目录；
     * 3、在专用线程池执行受限搜索。
     */
    public CodeSearchResult search(String appId, String commitId, String query, String path,
        Integer maximumResults) {
        String normalizedAppId = normalizeAppId(appId);
        String normalizedCommitId = normalizeCommitId(commitId);
        String normalizedQuery = requiredText(query, "query",
            properties.getMaximumQueryLength());
        String normalizedPath = normalizePath(path, false);
        int resultLimit = maximumResults == null ? 20 : maximumResults;
        if (resultLimit < 1 || resultLimit > properties.getMaximumSearchResults()) {
            throw new IllegalArgumentException("maximum_results 超出允许范围");
        }
        return executor.executeAndWait(() -> repositoryGateway.search(normalizedAppId,
            normalizedCommitId, normalizedQuery, normalizedPath, resultLimit));
    }

    /** 执行步骤：1、校验提交和文件路径；2、限制行区间；3、返回有界文件内容。 */
    public CodeFileContent readFile(String appId, String commitId, String filePath,
        Integer startLine, Integer endLine) {
        String normalizedAppId = normalizeAppId(appId);
        String normalizedCommitId = normalizeCommitId(commitId);
        String normalizedFilePath = normalizePath(filePath, true);
        int firstLine = startLine == null ? 1 : startLine;
        int lastLine = endLine == null ? firstLine + 99 : endLine;
        validateLineRange(firstLine, lastLine);
        return executor.executeAndWait(() -> repositoryGateway.readFile(normalizedAppId,
            normalizedCommitId, normalizedFilePath, firstLine, lastLine,
            properties.getMaximumOutputBytes()));
    }

    private void validateLineRange(int startLine, int endLine) {
        if (startLine < 1 || endLine < startLine) {
            throw new IllegalArgumentException("代码读取行区间不合法");
        }
        if ((long) endLine - startLine + 1 > properties.getMaximumReadLines()) {
            throw new IllegalArgumentException("单次读取行数超过允许上限");
        }
    }

    private String normalizeAppId(String appId) {
        String value = requiredText(appId, "app_id", 160);
        if (!APP_ID_PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException("app_id 格式不合法");
        }
        return value;
    }

    private String normalizeCommitId(String commitId) {
        String value = requiredText(commitId, "commit_id", 64);
        if (!COMMIT_ID_PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException("commit_id 必须是 40 或 64 位十六进制字符串");
        }
        return value.toLowerCase(Locale.ROOT);
    }

    /** 只接受仓库内相对路径，防止真实适配器接入后出现目录穿越。 */
    private String normalizePath(String path, boolean required) {
        if (path == null || path.isBlank()) {
            if (required) {
                throw new IllegalArgumentException("file_path 不能为空");
            }
            return "";
        }
        String value = path.strip();
        if (value.length() > properties.getMaximumPathLength() || value.startsWith("/")
            || value.contains("\\") || value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("代码路径格式不合法");
        }
        for (String segment : value.split("/", -1)) {
            if (segment.isBlank() || ".".equals(segment) || "..".equals(segment)) {
                throw new IllegalArgumentException("代码路径不能包含空目录、当前目录或上级目录");
            }
        }
        return value;
    }

    private String requiredText(String value, String fieldName, int maximumLength) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " 不能为空");
        }
        String normalized = value.strip();
        if (normalized.length() > maximumLength) {
            throw new IllegalArgumentException(fieldName + " 超过允许长度");
        }
        return normalized;
    }
}
