package com.aiagent.mcp.code;

import com.aiagent.mcp.code.model.CodeFileContent;
import com.aiagent.mcp.code.model.CodeSearchResult;
import com.aiagent.mcp.code.model.CodeVersionInfo;
import java.util.Optional;

/** 代码仓库读取边界，Mock 和真实代码平台实现遵循同一契约。 */
public interface CodeRepositoryGateway {

    /** 根据应用和镜像版本解析不可变代码版本。 */
    Optional<CodeVersionInfo> findVersion(String appId, String imageVersion);

    /** 在指定提交版本内执行纯文本搜索。 */
    CodeSearchResult search(String appId, String commitId, String query, String path, int maximumResults);

    /** 读取指定提交版本中的文件行区间。 */
    CodeFileContent readFile(String appId, String commitId, String filePath, int startLine, int endLine,
        int maximumOutputBytes);
}
