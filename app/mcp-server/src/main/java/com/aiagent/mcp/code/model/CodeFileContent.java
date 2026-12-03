package com.aiagent.mcp.code.model;

import lombok.Getter;

/** 指定提交版本中的代码文件片段。 */
@Getter
public class CodeFileContent {

    private final String appId;
    private final String repositoryId;
    private final String commitId;
    private final String filePath;
    private final int startLine;
    private final int endLine;
    private final int totalLines;
    private final boolean truncated;
    private final String content;

    public CodeFileContent(String appId, String repositoryId, String commitId, String filePath,
        int startLine, int endLine, int totalLines, boolean truncated, String content) {
        this.appId = appId;
        this.repositoryId = repositoryId;
        this.commitId = commitId;
        this.filePath = filePath;
        this.startLine = startLine;
        this.endLine = endLine;
        this.totalLines = totalLines;
        this.truncated = truncated;
        this.content = content;
    }
}
