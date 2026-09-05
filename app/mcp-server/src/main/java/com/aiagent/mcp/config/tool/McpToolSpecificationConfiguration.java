package com.aiagent.mcp.config.tool;

import com.aiagent.mcp.tool.CalculateTimeRangeTool;
import com.aiagent.mcp.tool.CurrentTimeTool;
import com.aiagent.mcp.tool.FindServiceEntryTool;
import com.aiagent.mcp.tool.McpProbeTool;
import com.aiagent.mcp.tool.QueryAppListByTracelogTool;
import com.aiagent.mcp.tool.QueryLogListByTracelogTool;
import com.aiagent.mcp.tool.QueryLogTool;
import com.aiagent.mcp.tool.QueryMoniHttpTool;
import com.aiagent.mcp.tool.QueryMoniTool;
import com.aiagent.mcp.tool.QueryPaladinConfigTool;
import com.aiagent.mcp.tool.QueryRateLimitRulesTool;
import com.aiagent.mcp.tool.QueryRedisClusterTool;
import com.aiagent.mcp.tool.QueryRedisValueTool;
import com.aiagent.mcp.tool.QueryServiceReleaseHistoryTool;
import com.aiagent.mcp.tool.QueryTraceIdByConditionTool;
import com.aiagent.mcp.tool.RagSearchTool;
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


    private static final String STABLE_GROUP = "stable";
    /** 灰度分组只用于发布过程，确认全量实例完成升级后再收敛到 stable。 */
    private static final String GRAY_GROUP = "gray";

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
            stable(factory, queryPaladinConfigTool)));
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
}
