package com.aiagent.mcp.code;

import com.aiagent.mcp.code.model.CodeFileContent;
import com.aiagent.mcp.code.model.CodeSearchResult;
import com.aiagent.mcp.code.model.CodeVersionInfo;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 关闭 Mock 后显式提示真实代码平台尚未接入，禁止静默回退到测试数据。 */
@Component
@ConditionalOnMissingBean(CodeRepositoryGateway.class)
@ConditionalOnProperty(prefix = "app.code-read", name = "mock-enabled", havingValue = "false")
public class UnavailableCodeRepositoryGateway implements CodeRepositoryGateway {

    @Override
    public Optional<CodeVersionInfo> findVersion(String appId, String imageVersion) {
        return Optional.empty();
    }

    @Override
    public CodeSearchResult search(String appId, String commitId, String query, String path,
        int maximumResults) {
        throw unavailable();
    }

    @Override
    public CodeFileContent readFile(String appId, String commitId, String filePath, int startLine,
        int endLine, int maximumOutputBytes) {
        throw unavailable();
    }

    private IllegalStateException unavailable() {
        return new IllegalStateException("真实代码仓库读取适配器未配置");
    }
}
