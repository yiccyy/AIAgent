package com.aiagent.mcp.config.tool;

import com.aiagent.mcp.tool.CalculateTimeRangeTool;
import com.aiagent.mcp.tool.CurrentTimeTool;
import com.aiagent.mcp.tool.ExecutePythonScriptTool;
import com.aiagent.mcp.tool.FindServiceEntryTool;
import com.aiagent.mcp.tool.McpProbeTool;
import com.aiagent.mcp.tool.QueryAppListByTracelogTool;
import com.aiagent.mcp.tool.QueryLogListByTracelogTool;
import com.aiagent.mcp.tool.QueryLogTool;
import com.aiagent.mcp.tool.QueryMoniHttpTool;
import com.aiagent.mcp.tool.QueryMoniTool;
import com.aiagent.mcp.tool.QueryPaladinConfigTool;
import com.aiagent.mcp.tool.QueryRateLimitRulesTool;
import com.aiagent.mcp.tool.ReadCodeFileTool;
import com.aiagent.mcp.tool.QueryRedisClusterTool;
import com.aiagent.mcp.tool.QueryRedisValueTool;
import com.aiagent.mcp.tool.QueryServiceReleaseHistoryTool;
import com.aiagent.mcp.tool.QueryTraceIdByConditionTool;
import com.aiagent.mcp.tool.RagSearchTool;
import com.aiagent.mcp.tool.SearchCodeTool;
import com.aiagent.mcp.tool.service.McpToolPublicationService;
import com.aiagent.mcp.tool.specification.McpToolDefinition;
import com.aiagent.mcp.tool.specification.McpToolDefinitions;
import com.aiagent.mcp.tool.specification.McpToolHandler;
import com.aiagent.mcp.tool.specification.McpToolSpecificationFactory;

import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 显式注册 MCP 工具及其发布分组，避免普通 Spring Bean 被意外暴露为外部工具。
 */
@Configuration
public class McpToolSpecificationConfiguration {
    @Resource
    private RagSearchTool ragSearchTool;
    @Resource
    private FindServiceEntryTool findServiceEntryTool;
    @Resource
    private McpProbeTool mcpProbeTool;
    @Resource
    private CurrentTimeTool currentTimeTool;
    @Resource
    private CalculateTimeRangeTool calculateTimeRangeTool;
    @Resource
    private QueryLogTool queryLogTool;
    @Resource
    private QueryTraceIdByConditionTool queryTraceIdByConditionTool;
    @Resource
    private QueryAppListByTracelogTool queryAppListByTracelogTool;
    @Resource
    private QueryLogListByTracelogTool queryLogListByTracelogTool;
    @Resource
    private QueryRateLimitRulesTool queryRateLimitRulesTool;
    @Resource
    private QueryRedisClusterTool queryRedisClusterTool;
    @Resource
    private QueryRedisValueTool queryRedisValueTool;
    @Resource
    private QueryMoniTool queryMoniTool;
    @Resource
    private QueryMoniHttpTool queryMoniHttpTool;
    @Resource
    private QueryServiceReleaseHistoryTool queryServiceReleaseHistoryTool;
    @Resource
    private QueryPaladinConfigTool queryPaladinConfigTool;
    @Resource
    private ExecutePythonScriptTool executePythonScriptTool;
    @Resource
    private SearchCodeTool searchCodeTool;
    @Resource
    private ReadCodeFileTool readCodeFileTool;


    private static final String STABLE_GROUP = "stable";
    /** 灰度分组只用于发布过程，确认全量实例完成升级后再收敛到 stable。 */
    private static final String GRAY_GROUP = "gray";
    /** 高风险执行工具使用独立分组，便于生产环境单独关闭。 */
    private static final String SANDBOX_GROUP = "sandbox";
    /** 源码读取工具独立发布，后续接入账号权限时不影响普通排障工具。 */
    private static final String SOURCE_CODE_GROUP = "source-code";

    /**
     * 明确列出需要发布的工具列表
     * 注册步骤：
     * 1、显式选择允许发布的工具；
     * 2、统一生成 Specification；
     * 3、绑定 stable 发布分组；
     * 4、构建不可变工具定义集合。
     */
    @Bean
    public McpToolDefinitions mcpToolDefinitions(McpToolSpecificationFactory factory) {
        return new McpToolDefinitions(List.of(
            stable(factory, ragSearchTool),
            stable(factory, findServiceEntryTool),
            // 探针工具作为灰度示例：代码先上线，工具后发布，便于观察 tools/list 的变化。
            gray(factory, mcpProbeTool),
            stable(factory, currentTimeTool),
            stable(factory, calculateTimeRangeTool),
            stable(factory, queryLogTool),
            stable(factory, queryTraceIdByConditionTool),
            stable(factory, queryAppListByTracelogTool),
            stable(factory, queryLogListByTracelogTool),
            stable(factory, queryRateLimitRulesTool),
            stable(factory, queryRedisClusterTool),
            stable(factory, queryRedisValueTool),
            stable(factory, queryMoniTool),
            stable(factory, queryMoniHttpTool),
            stable(factory, queryServiceReleaseHistoryTool),
            stable(factory, queryPaladinConfigTool),
            sandbox(factory, executePythonScriptTool),
            sourceCode(factory, searchCodeTool),
            sourceCode(factory, readCodeFileTool)));
    }

    /** 由发布服务筛选初始工具列表，配置中心切换后再动态增删服务端工具。 */
    @Bean
    public List<McpStatelessServerFeatures.SyncToolSpecification> mcpToolSpecifications(
        McpToolPublicationService publicationService) {
        return publicationService.initialSpecifications();
    }

    private McpToolDefinition stable(McpToolSpecificationFactory factory, McpToolHandler<?> handler) {
        return new McpToolDefinition(STABLE_GROUP, factory.create(handler));
    }

    /** 将工具绑定到 gray 分组，供全量升级后的发布切换使用。 */
    private McpToolDefinition gray(McpToolSpecificationFactory factory, McpToolHandler<?> handler) {
        return new McpToolDefinition(GRAY_GROUP, factory.create(handler));
    }

    /** 将脚本工具绑定到独立发布分组，不与普通查询工具共用开关。 */
    private McpToolDefinition sandbox(McpToolSpecificationFactory factory, McpToolHandler<?> handler) {
        return new McpToolDefinition(SANDBOX_GROUP, factory.create(handler));
    }

    /** 将源码读取工具放入独立分组，便于后续按账号和仓库权限动态控制。 */
    private McpToolDefinition sourceCode(McpToolSpecificationFactory factory, McpToolHandler<?> handler) {
        return new McpToolDefinition(SOURCE_CODE_GROUP, factory.create(handler));
    }
}
