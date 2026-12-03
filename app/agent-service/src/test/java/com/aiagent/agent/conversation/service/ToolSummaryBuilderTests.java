package com.aiagent.agent.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aiagent.agent.llm.Llm;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.ModelCallScope;
import com.aiagent.agent.tool.model.ToolResult;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 验证工具排障进度采用固定结构，并拒绝模型编造的证据。 */
class ToolSummaryBuilderTests {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ToolSummaryCodec codec = new ToolSummaryCodec(objectMapper);

    @Test
    void shouldBuildStructuredProgressAndRenderFixedSections() throws Exception {
        Llm llm = mock(Llm.class);
        when(llm.generateSummary(anyList(), any(ModelCallScope.class))).thenReturn(validModelResult());
        ToolSummaryBuilder builder = new ToolSummaryBuilder(llm, objectMapper, codec);

        String summary = builder.build("", "problem-1", sourceMessages(), compactedMessages());

        JsonNode root = objectMapper.readTree(summary);
        assertThat(root.get("version").asInt()).isEqualTo(1);
        assertThat(root.get("problemId").asText()).isEqualTo("problem-1");
        assertThat(root.get("confirmedFindings").get(0).get("evidenceIds").get(0).asLong()).isEqualTo(401L);
        assertThat(codec.renderForModel(summary, "problem-1"))
            .contains("【已经做了什么】", "【已经确认了什么】", "HikariPool", "401", "snapshot-1");
        ArgumentCaptor<ModelCallScope> scope = ArgumentCaptor.forClass(ModelCallScope.class);
        verify(llm).generateSummary(anyList(), scope.capture());
        assertThat(scope.getValue().getProblemId()).isEqualTo("problem-1");
        assertThat(scope.getValue().getPurpose()).isEqualTo("CONTEXT_SUMMARY");
    }

    @Test
    void shouldNotSummarizeSameToolCallTwice() {
        Llm llm = mock(Llm.class);
        ToolSummaryBuilder builder = new ToolSummaryBuilder(llm, objectMapper, codec);
        String previous = """
            {"version":1,"problemId":"problem-1","completedChecks":[{
            "groupKey":"db_pool","text":"已查询数据库连接池","toolCallIds":["tc-1"],
            "evidenceIds":[401],"keyQuotes":[],"snapshotKeys":["snapshot-1"]}],
            "confirmedFindings":[],"excludedDirections":[],"pendingItems":[]}
            """;

        String summary = builder.build(previous, "problem-1", sourceMessages(), compactedMessages());

        verifyNoInteractions(llm);
        assertThat(codec.renderForModel(summary, "problem-1")).containsOnlyOnce("已查询数据库连接池");
    }

    @Test
    void shouldRejectEvidenceNotFoundInSource() {
        Llm llm = mock(Llm.class);
        when(llm.generateSummary(anyList(), any(ModelCallScope.class))).thenReturn("""
            {"completedChecks":[],"confirmedFindings":[{
            "groupKey":"fake","text":"编造结论","toolCallIds":["tc-1"],
            "evidenceIds":[999],"keyQuotes":["原文不存在"],"snapshotKeys":[]}],
            "excludedDirections":[],"pendingItems":[]}
            """
        );
        ToolSummaryBuilder builder = new ToolSummaryBuilder(llm, objectMapper, codec);

        assertThatThrownBy(() -> builder.build("", "problem-1", sourceMessages(), compactedMessages()))
            .hasMessageContaining("无法验证的证据");
    }

    private List<LlmMessage> sourceMessages() {
        String result = """
            {"status":"SUCCESS","description":"查询完成",
            "result":{"message":"HikariPool - Connection is not available"},
            "evidenceIds":[401],"snapshotKey":"snapshot-1"}
            """;
        return List.of(LlmMessage.tool(List.of(new ToolResult("tc-1", "query_log", result))));
    }

    private List<LlmMessage> compactedMessages() {
        String result = """
            {"status":"SUCCESS","resultMode":"REFERENCE_ONLY","resultComplete":false,
            "evidenceIds":[401],"snapshotKey":"snapshot-1"}
            """;
        return List.of(LlmMessage.tool(List.of(new ToolResult("tc-1", "query_log", result))));
    }

    private String validModelResult() {
        return """
            {"completedChecks":[{"groupKey":"db_pool","text":"已查询数据库连接池日志",
            "toolCallIds":["tc-1"],"evidenceIds":[401],"keyQuotes":[],
            "snapshotKeys":["snapshot-1"]}],"confirmedFindings":[{
            "groupKey":"db_pool_timeout","text":"数据库连接池出现连接超时",
            "toolCallIds":["tc-1"],"evidenceIds":[401],
            "keyQuotes":["HikariPool - Connection is not available"],
            "snapshotKeys":["snapshot-1"]}],"excludedDirections":[],"pendingItems":[]}
            """;
    }
}
