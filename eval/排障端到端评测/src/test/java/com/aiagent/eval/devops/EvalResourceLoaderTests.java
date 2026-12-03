package com.aiagent.eval.devops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

/** 分离式盲测资源的角色边界和答案泄露门禁测试。 */
class EvalResourceLoaderTests {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldMergeBlindCasePartsOnlyAtExecutionTime() throws IOException {
        // 1、只通过 manifest 读取两侧文件；2、在内存合并；3、确认完整评分字段可用。
        Path manifest = Path.of(System.getProperty("aiagent.eval.dir", "."))
            .resolve("盲测新增开发集/manifest.json");
        var cases = new EvalResourceLoader(objectMapper).loadCases(manifest);

        assertThat(cases).hasSize(6);
        assertThat(cases.get(0).getUserInput()).doesNotContain("color route miss");
        assertThat(cases.get(0).getExpectedRootCauseKeywords()).contains("color route miss");
    }

    @Test
    void shouldRejectAnswerKeywordCopiedIntoPublicQuestion(@TempDir Path tempDir) throws IOException {
        // 题面角色若复制私有根因，编译阶段必须失败，避免答案反向塑造问题。
        Path questions = tempDir.resolve("questions.json");
        Path answers = tempDir.resolve("answers.json");
        Path manifest = tempDir.resolve("manifest.json");
        Files.writeString(questions, """
            {"cases":[{"case_id":"C-TEST-0001","title":"页面异常",
            "user_input":"页面出现 legacy_qn_filter_rewrite_v3，请排查"}]}
            """);
        Files.writeString(answers, """
            {"cases":[{"case_id":"C-TEST-0001","case_type":"golden_diagnosis",
            "information_level":"full","expected_root_cause_keywords":["legacy_qn_filter_rewrite_v3"],
            "required_tools":[],"required_evidence_keywords":[],"expected_questions":[],
            "expected_boundaries":[],"expected_behavior":[],"forbidden_behaviors":["我猜测"],
            "judge_rubric":"必须基于证据"}]}
            """);
        Files.writeString(manifest, "{\"question_file\":\"questions.json\",\"answer_file\":\"answers.json\"}");

        assertThatThrownBy(() -> new EvalResourceLoader(objectMapper).loadCases(manifest))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("答案泄露");
    }
}
