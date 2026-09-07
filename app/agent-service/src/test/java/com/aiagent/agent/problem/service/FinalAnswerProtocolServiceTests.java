package com.aiagent.agent.problem.service;

import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.problem.entity.EvidenceEntity;
import com.aiagent.agent.task.enums.TaskOutcome;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.concurrent.Callable;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

/** 验证最终回答协议只接受当前问题证据，并由 Harness 统一渲染引用。 */
class FinalAnswerProtocolServiceTests {

    private ConversationMapper conversationMapper;
    private FinalAnswerProtocolService protocolService;
    private EvidencePresentationService evidencePresentationService;

    @BeforeEach
    void setUp() {
        conversationMapper = mock(ConversationMapper.class);
        DatabaseOperationExecutor databaseExecutor = mock(DatabaseOperationExecutor.class);
        when(databaseExecutor.execute(any(Callable.class))).thenAnswer(invocation ->
            ((Callable<?>) invocation.getArgument(0)).call());
        EvidenceEntity evidence = new EvidenceEntity();
        evidence.setId(10L);
        evidence.setSourceType("TRACE");
        evidence.setCreatedAt(LocalDateTime.of(2026, 9, 6, 12, 0));
        evidence.setEvidenceSummary("{\"description\":\"工具执行成功\",\"result\":{\"code\":0,"
            + "\"coupon_scope\":\"movie\"}}");
        when(conversationMapper.findEvidenceInProblem("task-1", "problem-1", 10L)).thenReturn(evidence);
        evidencePresentationService = new EvidencePresentationService(new ObjectMapper());
        protocolService = new FinalAnswerProtocolService(conversationMapper, databaseExecutor,
            new ObjectMapper(), evidencePresentationService);
    }

    @Test
    void shouldRenderOnlyValidatedClaimsAndEvidence() {
        String content = "{\"claims\":["
            + "{\"type\":\"FACT\",\"text\":\"接口返回 500\",\"evidenceIds\":[10]},"
            + "{\"type\":\"CONCLUSION\",\"text\":\"服务异常\",\"evidenceIds\":[10]}]}";

        FinalAnswerProtocolService.ValidatedAnswer answer = protocolService.validate(
            "task-1", "problem-1", TaskOutcome.RESOLVED, content);

        assertThat(answer.content()).contains("接口返回 500")
            .contains("依据：链路追踪日志（2026-09-06 12:00:00）：工具执行成功；关键字段：返回码=0；优惠券适用范围=movie")
            .doesNotContain("[证据: #10]");
        assertThat(answer.claims()).hasSize(2);
    }

    @Test
    void shouldRejectEvidenceFromAnotherProblem() {
        when(conversationMapper.findEvidenceInProblem("task-1", "problem-1", 99L)).thenReturn(null);
        String content = "{\"claims\":[{\"type\":\"CONCLUSION\",\"text\":\"异常\","
            + "\"evidenceIds\":[99]}]}";

        assertThatThrownBy(() -> protocolService.validate("task-1", "problem-1", TaskOutcome.RESOLVED, content))
            .hasMessageContaining("不属于当前问题");
    }

    @Test
    void shouldAllowEvidenceFreeLimitationButRequireEvidenceForConclusion() {
        String limitation = "{\"claims\":[{\"type\":\"LIMITATION\",\"text\":\"证据不足\","
            + "\"evidenceIds\":[]}]}";
        assertThat(protocolService.validate("task-1", "problem-1", TaskOutcome.NO_CONCLUSION, limitation)
            .content()).contains("证据不足");

        String conclusion = "{\"claims\":[{\"type\":\"CONCLUSION\",\"text\":\"异常\","
            + "\"evidenceIds\":[]}]}";
        assertThatThrownBy(() -> protocolService.validate("task-1", "problem-1", TaskOutcome.NO_CONCLUSION,
            conclusion)).hasMessageContaining("必须引用证据");
    }
}
