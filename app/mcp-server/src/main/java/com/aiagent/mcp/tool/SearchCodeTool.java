package com.aiagent.mcp.tool;

import com.aiagent.mcp.code.CodeReadService;
import com.aiagent.mcp.code.model.CodeSearchResult;
import com.aiagent.mcp.tool.constant.McpToolResultFactory;
import com.aiagent.mcp.tool.request.SearchCodeToolRequest;
import com.aiagent.mcp.tool.specification.McpToolHandler;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 根据日志等排障证据中的稳定关键词定位指定发布版本的代码位置。 */
@Component
public class SearchCodeTool implements McpToolHandler<SearchCodeToolRequest> {

    private final CodeReadService codeReadService;

    public SearchCodeTool(CodeReadService codeReadService) {
        this.codeReadService = codeReadService;
    }

    @Override
    public String getToolName() {
        return "search_code";
    }

    @Override
    public String getToolDescription() {
        return "使用日志、异常、接口或方法关键词，在 appId 对应仓库的指定 commitId 中"
            + "定位代码文件和行号。";
    }

    @Override
    public Class<SearchCodeToolRequest> getRequestType() {
        return SearchCodeToolRequest.class;
    }

    /** 只负责受控文本定位，不接受仓库地址、正则表达式或任意命令。 */
    @Override
    public Map<String, Object> execute(SearchCodeToolRequest request) {
        CodeSearchResult result = codeReadService.search(request.getAppId(), request.getCommitId(),
            request.getQuery(), request.getPath(), request.getMaximumResults());
        return result.getMatches().isEmpty()
            ? McpToolResultFactory.noData(result) : McpToolResultFactory.success(result);
    }
}
