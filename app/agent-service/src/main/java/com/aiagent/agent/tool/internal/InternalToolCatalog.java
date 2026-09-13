package com.aiagent.agent.tool.internal;

import com.aiagent.agent.tool.api.ToolCatalog;
import com.aiagent.agent.tool.model.ToolDefinition;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 应用内部工具目录，只负责声明内部控制工具及其可用范围。 */
@Component
@RequiredArgsConstructor
public class InternalToolCatalog implements ToolCatalog {

    private final AgentControlToolProvider toolProvider;
    private final ToolResultSnapshotToolProvider snapshotToolProvider;

    /** 返回问题排查模式的全部内部工具定义。 */
    @Override
    public List<ToolDefinition> listAvailableTools() {
        return java.util.stream.Stream.concat(toolProvider.getTools().stream(),
            snapshotToolProvider.getTools().stream()).toList();
    }

    /** 返回工具额度耗尽后仍允许调用的结束工具定义。 */
    public List<ToolDefinition> listTerminalTools() {
        return toolProvider.getTerminalTools();
    }
}
