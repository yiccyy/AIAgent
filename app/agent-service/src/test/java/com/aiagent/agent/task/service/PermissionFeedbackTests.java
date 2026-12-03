package com.aiagent.agent.task.service;

import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.observability.TimeConsistencyMonitor;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.entity.ToolExecutionEntity;
import com.aiagent.agent.task.event.ToolExecutionResponse;
import com.aiagent.agent.tool.model.ToolErrorType;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.model.ToolResultStatus;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 验证实时、历史和最终兜底回答对权限限制的表达一致，且不把查询拒绝当作业务证据。 */
class PermissionFeedbackTests {

    private final TaskFailureAnswerService answers = new TaskFailureAnswerService();

    /** 权限拒绝与权限依赖故障在实时工具摘要中必须明确区分。 */
    @Test
    void shouldShowSpecificPermissionReasons() {
        assertThat(ToolDisplayResolver.summary(denied())).isEqualTo("无权限，查询未执行");
        assertThat(ToolDisplayResolver.summary(unavailable())).isEqualTo("权限校验暂不可用，查询未执行");
        assertThat(ToolDisplayResolver.summary("REJECTED", 0, null)).isEqualTo("本次查询未执行");
        assertThat(ToolDisplayResolver.summary("REJECTED", 0, "LEGACY_ERROR")).isEqualTo("本次查询未执行");
    }

    /** 通过正式历史查询入口验证 error_type 被读取；原始异常与结果正文不能出现在用户摘要中。 */
    @Test
    void shouldPreservePermissionReasonsInHistoricalTimeline() {
        ConversationMapper mapper = mock(ConversationMapper.class);
        DatabaseOperationExecutor executor = mock(DatabaseOperationExecutor.class);
        when(executor.execute(any())).thenAnswer(invocation -> ((Callable<?>) invocation.getArgument(0)).call());
        AgentTaskEntity task = new AgentTaskEntity();
        task.setId("task");
        task.setStatus("COMPLETED");
        task.setStartedAt(java.time.Instant.now());
        task.setCompletedAt(task.getStartedAt());
        when(mapper.findTask("task", "tenant", "alice")).thenReturn(task);
        when(mapper.listTaskEvents(List.of("task"))).thenReturn(List.of());
        when(mapper.listEvidence("task")).thenReturn(List.of());
        when(mapper.listToolExecutions("task")).thenReturn(List.of(entity(denied()), entity(unavailable())));
        AgentTaskQueryService query = new AgentTaskQueryService(mapper, executor, new ObjectMapper(),
            Clock.systemUTC(), mock(TimeConsistencyMonitor.class));
        var timeline = query.getOwnedTaskTimeline(new UserRequestContext("tenant", "alice"), "task");
        var tools = timeline.getSteps().stream().flatMap(step -> step.getTools().stream()).toList();
        assertThat(tools).extracting(ToolExecutionResponse::getSummary)
            .containsExactly("无权限，查询未执行", "权限校验暂不可用，查询未执行");
        assertThat(tools).allMatch(tool -> "REJECTED".equals(tool.getStatus()) && !tool.isSuccess());
        assertThat(new ObjectMapper().writeValueAsString(timeline)).doesNotContain("私密远端响应");
    }

    /** 全部查询没有授权时，说明没有取得证据并指向权限申请，不追问已知的环境和时间。 */
    @Test
    void shouldExplainAllDeniedWithoutInventingFacts() {
        String answer = answers.renderUnableToConfirm(context(List.of(denied())), "服务查询受限");
        assertThat(answer).contains("证据不足以确认根因", "已登记证据：0 条", "查询服务日志因无权限未执行",
            "申请或确认相关服务的查询权限", "不能据此认定服务正常")
            .doesNotContain("建议补充更明确的时间范围", "最终原因已经通过");
    }

    /** 部分成功不等于证据充分；保留取得的证据数量，同时指出缺失查询来源。 */
    @Test
    void shouldKeepEvidenceAndExplainRemainingGap() {
        ToolExecutionResult metric = ToolExecutionResult.success("metric", "query_moni", ToolResultStatus.SUCCESS,
            "查询成功", new ObjectMapper().createObjectNode().put("errorCount", 5), 1).withEvidenceIds(List.of(11L));
        String answer = answers.renderUnableToConfirm(context(List.of(denied(), metric)), "缺少触发条件证据");
        assertThat(answer).contains("其中 1 次得到明确结果", "已登记证据：1 条",
            "查询服务指标", "查询服务日志因无权限未执行", "缺少触发条件证据", "证据不足以确认根因");
    }

    /** 权限服务故障不能被翻译成申请权限，也不能隐藏系统未能校验的事实。 */
    @Test
    void shouldSuggestRetryOnlyForUnavailableCheck() {
        String answer = answers.renderUnableToConfirm(context(List.of(unavailable())), "无法完成查询");
        assertThat(answer).contains("权限校验暂不可用", "权限校验恢复后", "不代表你没有权限")
            .doesNotContain("请申请", "因无权限未执行");
        assertThat(answers.renderKnowledgeBudgetReached(context(List.of(unavailable())), "查询预算耗尽"))
            .contains("权限校验恢复后").doesNotContain("请申请");
    }

    /** 模拟真实历史记录中已保存的错误类型，确保展示不依赖模型结果正文。 */
    private ToolExecutionEntity entity(ToolExecutionResult result) {
        ToolExecutionEntity entity = new ToolExecutionEntity();
        entity.setToolCallId(result.getToolCallId());
        entity.setToolName(result.getToolName());
        entity.setStatus("REJECTED");
        entity.setErrorType(result.getErrorType().name());
        entity.setErrorMessage("私密远端响应");
        entity.setResultSentToModel("私密远端响应");
        return entity;
    }

    /** 固定权限拒绝没有证据，也没有工具执行尝试。 */
    private ToolExecutionResult denied() {
        return ToolExecutionResult.error("denied", "query_log", ToolErrorType.PERMISSION_DENIED, false, 0);
    }

    /** 构造校验不可用，供验证其与明确拒绝的展示差异。 */
    private ToolExecutionResult unavailable() {
        return ToolExecutionResult.error("unavailable", "query_moni",
            ToolErrorType.PERMISSION_CHECK_UNAVAILABLE, false, 0);
    }

    /** 兜底回答只依赖已完成执行记录，不读取模型自行编写的结论。 */
    private AgentExecutionContext context(List<ToolExecutionResult> results) {
        AgentExecutionContext context = mock(AgentExecutionContext.class);
        when(context.getToolExecutions()).thenReturn(results);
        return context;
    }
}
