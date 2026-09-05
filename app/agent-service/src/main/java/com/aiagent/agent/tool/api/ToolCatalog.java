package com.aiagent.agent.tool.api;

import com.aiagent.agent.tool.model.ToolDefinition;

import java.util.List;

/** 提供当前应用可用工具定义的只读目录。 */
public interface ToolCatalog {

    /** 返回当前任务可以看到的不可变工具定义。 */
    List<ToolDefinition> listAvailableTools();
}
