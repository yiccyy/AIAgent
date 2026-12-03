package com.aiagent.mcp.code.model;

import java.util.List;
import lombok.Getter;

/** 指定提交版本的代码搜索结果。 */
@Getter
public class CodeSearchResult {

    private final String appId;
    private final String repositoryId;
    private final String commitId;
    private final String query;
    private final int totalMatches;
    private final boolean truncated;
    private final List<CodeSearchMatch> matches;

    public CodeSearchResult(String appId, String repositoryId, String commitId, String query,
        int totalMatches, boolean truncated, List<CodeSearchMatch> matches) {
        this.appId = appId;
        this.repositoryId = repositoryId;
        this.commitId = commitId;
        this.query = query;
        this.totalMatches = totalMatches;
        this.truncated = truncated;
        this.matches = List.copyOf(matches);
    }
}
