package com.aiagent.mcp.code.model;

import lombok.Getter;

/** 业务服务运行版本对应的代码仓库事实。 */
@Getter
public class CodeVersionInfo {

    private final String appId;
    private final String repositoryId;
    private final String repositoryUrl;
    private final String imageVersion;
    private final String branch;
    private final String commitId;

    public CodeVersionInfo(String appId, String repositoryId, String repositoryUrl, String imageVersion,
        String branch, String commitId) {
        this.appId = appId;
        this.repositoryId = repositoryId;
        this.repositoryUrl = repositoryUrl;
        this.imageVersion = imageVersion;
        this.branch = branch;
        this.commitId = commitId;
    }
}
