package com.aiagent.mcp.code.model;

import java.util.List;
import lombok.Getter;

/** 单个代码搜索命中，保留定位所需的行号和有限上下文。 */
@Getter
public class CodeSearchMatch {

    private final String filePath;
    private final int lineNumber;
    private final String lineContent;
    private final List<String> beforeLines;
    private final List<String> afterLines;

    public CodeSearchMatch(String filePath, int lineNumber, String lineContent,
        List<String> beforeLines, List<String> afterLines) {
        this.filePath = filePath;
        this.lineNumber = lineNumber;
        this.lineContent = lineContent;
        this.beforeLines = List.copyOf(beforeLines);
        this.afterLines = List.copyOf(afterLines);
    }
}
