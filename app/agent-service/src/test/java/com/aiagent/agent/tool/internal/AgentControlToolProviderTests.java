package com.aiagent.agent.tool.internal;

import com.aiagent.agent.problem.service.EvidenceLoopService;
import com.aiagent.agent.tool.model.PreparedToolExecution;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolDefinition;
import com.aiagent.agent.tool.api.ToolInvocationTarget;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.model.ToolResultStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** 验证 Agent 内部控制工具的结果协议和结束权限边界。 */
class AgentControlToolProviderTests {

    private EvidenceLoopService evidenceLoopService;
    private AgentControlToolProvider provider;

    @BeforeEach
    void setUp() {
        evidenceLoopService = mock(EvidenceLoopService.class);
        provider = new AgentControlToolProvider(evidenceLoopService, new ObjectMapper());
    }

    @Test
    void shouldAcceptNoConclusionTaskOutcome() {
        // 1、提交非最终结论结果；2、执行内部工具；3、验证返回稳定的成功协议。
        PreparedToolExecution execution = execution(AgentControlToolProvider.SUBMIT_TASK_OUTCOME,
            "{\"outcome\":\"UNABLE_TO_CONFIRM\",\"reason\":\"用户询问能力\"}");

        ToolExecutionResult result = provider.runTool("task-1", "executor-1", 1, 1, execution);

        assertThat(result.getStatus()).isEqualTo(ToolResultStatus.SUCCESS);
        assertThat(result.getResult().path("accepted").asBoolean()).isTrue();
        assertThat(result.getResult().path("outcome").asText()).isEqualTo("UNABLE_TO_CONFIRM");
    }

    @Test
    void shouldKeepNaturalLanguageAnswerInTaskOutcomeResult() {
        // 1、提交任务结果和自然语言回答；2、执行内部工具；
        // 3、验证回答可被 Harness 继续收口。
        PreparedToolExecution execution = execution(AgentControlToolProvider.SUBMIT_TASK_OUTCOME,
            "{\"outcome\":\"UNABLE_TO_CONFIRM\",\"reason\":\"信息不足\","
                + "\"answer\":\"当前证据不足，暂时无法确认根因。\"}");

        ToolExecutionResult result = provider.runTool("task-1", "executor-1", 1, 1, execution);

        assertThat(result.getResult().path("answer").asText())
            .isEqualTo("当前证据不足，暂时无法确认根因。");
    }

    @Test
    void shouldRejectResolvedOutcomeOutsideFinalReasonTool() {
        // 1、尝试绕过最终原因工具提交 RESOLVED；2、执行参数校验；
        // 3、验证 Harness 明确拒绝。
        PreparedToolExecution execution = execution(AgentControlToolProvider.SUBMIT_TASK_OUTCOME,
            "{\"outcome\":\"RESOLVED\",\"reason\":\"尝试绕过门禁\"}");

        ToolExecutionResult result = provider.runTool("task-1", "executor-1", 1, 1, execution);

        assertThat(result.getStatus()).isEqualTo(ToolResultStatus.REJECTED);
        assertThat(result.getResult()).isNull();
    }

    @Test
    void shouldBuildWaitingDataFromConfirmationQuestion() {
        // 1、只提交确认问题；2、执行任务结果工具；
        // 3、验证 Harness 生成可持久化等待数据。
        PreparedToolExecution execution = execution(AgentControlToolProvider.SUBMIT_TASK_OUTCOME,
            "{\"outcome\":\"NEED_USER_CONFIRMATION\",\"reason\":\"缺少环境\",\"question\":\"请确认环境\"}");

        ToolExecutionResult result = provider.runTool("task-1", "executor-1", 1, 1, execution);

        assertThat(result.getStatus()).isEqualTo(ToolResultStatus.SUCCESS);
        assertThat(result.getResult().path("waitingData").path("question").asText()).isEqualTo("请确认环境");
    }

    @Test
    void shouldMapBusinessRejectionToRejectedToolResult() {
        // 1、模拟最终原因业务门禁拒绝；2、执行内部工具；3、验证不再包装为 SUCCESS。
        ObjectNode rejected = new ObjectMapper().createObjectNode();
        rejected.put("accepted", false);
        rejected.put("description", "最终原因缺少支持证据");
        when(evidenceLoopService.recordFinalReason(anyString(), anyString(), anyLong(), any()))
            .thenReturn(rejected);
        PreparedToolExecution execution = execution(AgentControlToolProvider.RECORD_FINAL_REASON,
            "{\"mainReasonId\":1,\"evidenceIds\":[1],\"confidence\":\"POSSIBLE\"}");

        ToolExecutionResult result = provider.runTool("task-1", "executor-1", 1, 1, execution);

        assertThat(result.getStatus()).isEqualTo(ToolResultStatus.REJECTED);
        assertThat(result.getDescription()).isEqualTo("最终原因缺少支持证据");
    }

    @Test
    void shouldKeepNaturalLanguageAnswerInFinalReasonResult() {
        // 1、提交已通过证据门禁的最终原因和回答；2、执行内部工具；
        // 3、验证回答随结构化接受结果返回。
        ObjectNode accepted = new ObjectMapper().createObjectNode();
        accepted.put("accepted", true);
        accepted.put("description", "最终原因已接受");
        when(evidenceLoopService.recordFinalReason(anyString(), anyString(), anyLong(), any()))
            .thenReturn(accepted);
        PreparedToolExecution execution = execution(AgentControlToolProvider.RECORD_FINAL_REASON,
            "{\"mainReasonId\":1,\"evidenceIds\":[1],\"confidence\":\"CONFIRMED\","
                + "\"answer\":\"已确认根因是配置错误。\"}");

        ToolExecutionResult result = provider.runTool("task-1", "executor-1", 1, 1, execution);

        assertThat(result.getStatus()).isEqualTo(ToolResultStatus.SUCCESS);
        assertThat(result.getResult().path("answer").asText()).isEqualTo("已确认根因是配置错误。");
    }

    /** 根据真实内部工具定义构造已经通过前置校验的执行计划。 */
    private PreparedToolExecution execution(String toolName, String arguments) {
        ToolDefinition definition = provider.getTools().stream()
            .filter(tool -> toolName.equals(tool.name()))
            .findFirst().orElseThrow();
        ToolCall call = new ToolCall(
            "call-" + toolName, "function", toolName, arguments);
        ToolInvocationTarget target = (input, context) -> definition.name();
        return PreparedToolExecution.executable(call, target, arguments, "schema-hash");
    }
}
