package com.aiagent.agent.tool.service;

import com.aiagent.agent.tool.internal.AgentControlToolProvider;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolCallValidationResult;
import com.aiagent.agent.tool.model.ToolErrorType;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 验证入口服务定位形成模型轮次屏障，同时不影响普通独立工具并行计划。
 */
class ToolBatchDependencyPlannerTests {

    private final ToolBatchDependencyPlanner planner = new ToolBatchDependencyPlanner();

    @Test
    void shouldRejectOtherToolsInServiceEntryLookupBatch() {
        // 1、同批提交入口定位和实时工具；2、规划依赖；3、验证实时工具等待下一轮。
        List<ToolCallValidationResult> result = planner.plan(List.of(
            ToolCallValidationResult.allowed(toolCall("call-entry", "findServiceEntry")),
            ToolCallValidationResult.allowed(toolCall("call-log", "queryServiceLogs"))));

        assertThat(result.get(0).isAllowed()).isTrue();
        assertThat(result.get(1).rejectionType()).isEqualTo(ToolErrorType.DEPENDENCY_NOT_READY);
    }

    @Test
    void shouldKeepIndependentToolBatchUnchanged() {
        // 1、提交两个互不依赖的实时工具；2、规划依赖；3、验证二者仍可并发执行。
        List<ToolCallValidationResult> result = planner.plan(List.of(
            ToolCallValidationResult.allowed(toolCall("call-log", "queryServiceLogs")),
            ToolCallValidationResult.allowed(toolCall("call-metric", "queryServiceMetrics"))));

        assertThat(result).allMatch(ToolCallValidationResult::isAllowed);
    }

    @Test
    void shouldWaitForReleaseBeforeSearchingCode() {
        // 1、同批查询发布记录和搜索代码；2、规划依赖；3、验证搜索等待 commitId 返回。
        List<ToolCallValidationResult> result = planner.plan(List.of(
            ToolCallValidationResult.allowed(toolCall("call-release", "query_service_release_history")),
            ToolCallValidationResult.allowed(toolCall("call-search", "search_code"))));

        assertThat(result.get(0).isAllowed()).isTrue();
        assertThat(result.get(1).rejectionType()).isEqualTo(ToolErrorType.DEPENDENCY_NOT_READY);
    }

    @Test
    void shouldWaitForSearchBeforeReadingCodeFile() {
        // 1、同批搜索和读取代码；2、规划依赖；3、验证读取等待真实文件路径返回。
        List<ToolCallValidationResult> result = planner.plan(List.of(
            ToolCallValidationResult.allowed(toolCall("call-search", "search_code")),
            ToolCallValidationResult.allowed(toolCall("call-read", "read_code_file"))));

        assertThat(result.get(0).isAllowed()).isTrue();
        assertThat(result.get(1).rejectionType()).isEqualTo(ToolErrorType.DEPENDENCY_NOT_READY);
    }

    @Test
    void shouldKeepCodeSearchIndependentFromUnrelatedQuery() {
        // 代码搜索只依赖上一轮已取得的 commitId，不阻止本轮无数据依赖的其他查询并发。
        List<ToolCallValidationResult> result = planner.plan(List.of(
            ToolCallValidationResult.allowed(toolCall("call-search", "search_code")),
            ToolCallValidationResult.allowed(toolCall("call-metric", "queryServiceMetrics"))));

        assertThat(result).allMatch(ToolCallValidationResult::isAllowed);
    }

    @Test
    void shouldRejectMixedTerminalAndQueryTools() {
        // 1、同批提交任务结束工具和查询工具；2、规划结束屏障；
        // 3、验证整批都不会执行。
        List<ToolCallValidationResult> result = planner.plan(List.of(
            ToolCallValidationResult.allowed(toolCall("call-outcome",
                AgentControlToolProvider.SUBMIT_TASK_OUTCOME)),
            ToolCallValidationResult.allowed(toolCall("call-log", "queryServiceLogs"))));

        assertThat(result).allSatisfy(decision -> {
            assertThat(decision.isAllowed()).isFalse();
            assertThat(decision.rejectionType()).isEqualTo(ToolErrorType.DEPENDENCY_NOT_READY);
        });
    }

    private ToolCall toolCall(String id, String name) {
        return new ToolCall(id, "function", name, "{}");
    }
}
