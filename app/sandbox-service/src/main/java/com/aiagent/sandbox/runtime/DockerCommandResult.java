package com.aiagent.sandbox.runtime;

import lombok.Getter;

/** 单次 Docker 管理命令结果。 */
@Getter
public class DockerCommandResult {

    private final int exitCode;
    private final String standardOutput;
    private final String standardError;

    public DockerCommandResult(int exitCode, String standardOutput, String standardError) {
        this.exitCode = exitCode;
        this.standardOutput = standardOutput;
        this.standardError = standardError;
    }

    public boolean isSuccess() {
        return exitCode == 0;
    }
}
