package com.aiagent.mcp.tool;

import com.aiagent.mcp.code.CodeReadService;
import com.aiagent.mcp.code.model.CodeFileContent;
import com.aiagent.mcp.tool.constant.McpToolResultFactory;
import com.aiagent.mcp.tool.request.ReadCodeFileToolRequest;
import com.aiagent.mcp.tool.specification.McpToolHandler;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 读取 search_code 已定位文件的有限行区间，供模型分析相关方法。 */
@Component
public class ReadCodeFileTool implements McpToolHandler<ReadCodeFileToolRequest> {

    private final CodeReadService codeReadService;

    public ReadCodeFileTool(CodeReadService codeReadService) {
        this.codeReadService = codeReadService;
    }

    @Override
    public String getToolName() {
        return "read_code_file";
    }

    @Override
    public String getToolDescription() {
        return "读取 appId 对应仓库指定 commitId 下的文件片段；"
            + "文件路径应来自 search_code 的命中结果。";
    }

    @Override
    public Class<ReadCodeFileToolRequest> getRequestType() {
        return ReadCodeFileToolRequest.class;
    }

    @Override
    public Map<String, Object> execute(ReadCodeFileToolRequest request) {
        CodeFileContent result = codeReadService.readFile(request.getAppId(), request.getCommitId(),
            request.getFilePath(), request.getStartLine(), request.getEndLine());
        return McpToolResultFactory.success(result);
    }
}
