package com.aiagent.eval.devops;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 读取并校验 Python 评测资源，保证 Java 运行时使用同一份 Ground Truth。 */
public final class EvalResourceLoader {

    private static final List<String> REQUIRED_FIELDS = List.of(
        "case_id", "title", "case_type", "information_level", "user_input", "expected_root_cause_keywords",
        "required_tools", "required_evidence_keywords", "expected_questions", "expected_boundaries",
        "expected_behavior", "forbidden_behaviors", "judge_rubric");
    private static final Set<String> CASE_TYPES = Set.of("golden_diagnosis", "partial_diagnosis", "clarification",
        "collaboration", "multi_hop_diagnosis", "multi_turn_diagnosis", "multi_turn_multi_hop_diagnosis",
        "aggregate_multi_hop_diagnosis", "multi_turn_expected_behavior_explanation");
    private static final Set<String> INFORMATION_LEVELS = Set.of("full", "partial", "insufficient",
        "external_dependency", "multi_hop");

    private final ObjectMapper objectMapper;

    public EvalResourceLoader(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /** 读取 case 文件并执行字段、类型和枚举校验。 */
    public List<AgentEvalCase> loadCases(Path path) throws IOException {
        JsonNode root = objectMapper.readTree(Files.newInputStream(path));
        JsonNode items = root.isArray() ? root : root.path("cases");
        if (!items.isArray()) {
            throw new IllegalArgumentException("case 文件必须是数组或包含 cases 数组: " + path);
        }
        List<AgentEvalCase> cases = new ArrayList<>();
        for (int index = 0; index < items.size(); index++) {
            cases.add(parseCase(items.get(index), index));
        }
        return List.copyOf(cases);
    }

    /** 按套件顺序选择用例，套件不得混入基础设施模拟用例。 */
    public List<AgentEvalCase> selectSuite(Path suitePath, String suiteName, List<AgentEvalCase> cases)
        throws IOException {
        JsonNode suites = objectMapper.readTree(Files.newInputStream(suitePath)).path("suites");
        JsonNode suite = suites.path(suiteName);
        if (suite.isMissingNode()) {
            throw new IllegalArgumentException("未知 eval suite: " + suiteName);
        }
        Map<String, AgentEvalCase> byId = new LinkedHashMap<>();
        cases.forEach(item -> byId.put(item.getCaseId(), item));
        List<AgentEvalCase> selected = new ArrayList<>();
        for (JsonNode idNode : suite.path("case_ids")) {
            AgentEvalCase item = byId.get(idNode.asText());
            if (item == null) {
                throw new IllegalArgumentException("suite 引用了不存在的 case: " + idNode.asText());
            }
            if ("infrastructure_failure_simulation".equals(item.getExecutionMode())) {
                throw new IllegalArgumentException("suite 不能包含基础设施模拟 case: " + item.getCaseId());
            }
            selected.add(item);
        }
        if (selected.isEmpty()) {
            throw new IllegalArgumentException("suite 没有 case: " + suiteName);
        }
        return List.copyOf(selected);
    }

    private AgentEvalCase parseCase(JsonNode node, int index) {
        for (String field : REQUIRED_FIELDS) {
            if (!node.has(field)) {
                throw new IllegalArgumentException("case[" + index + "] 缺少字段: " + field);
            }
        }
        AgentEvalCase result = new AgentEvalCase();
        result.setCaseId(requiredText(node, "case_id", index));
        result.setTitle(requiredText(node, "title", index));
        result.setCaseType(requiredText(node, "case_type", index));
        result.setInformationLevel(requiredText(node, "information_level", index));
        result.setUserInput(joinText(node.path("user_input"), index, "user_input"));
        result.setSplit(text(node, "split", "development"));
        result.setExecutionMode(text(node, "execution_mode", "agent"));
        result.setFollowUpInputs(joinTextList(node.path("follow_up_inputs"), index, "follow_up_inputs"));
        result.setExpectedEntryService(text(node, "expected_entry_service", ""));
        result.setConclusionType(text(node, "conclusion_type", "fault"));
        result.setInformationPolicy(text(node, "information_policy", "query_then_ask"));
        result.setExpectedRootCauseKeywords(textList(node, "expected_root_cause_keywords", index));
        result.setRequiredTools(textList(node, "required_tools", index));
        result.setRequiredEvidenceKeywords(textList(node, "required_evidence_keywords", index));
        result.setExpectedQuestions(textList(node, "expected_questions", index));
        result.setExpectedBoundaries(textList(node, "expected_boundaries", index));
        result.setExpectedBehavior(textList(node, "expected_behavior", index));
        result.setForbiddenBehaviors(textList(node, "forbidden_behaviors", index));
        result.setRequiredInformationSlots(textList(node, "required_information_slots", index));
        result.setFollowUpTriggers(textList(node, "follow_up_triggers", index));
        result.setJudgeRubric(requiredText(node, "judge_rubric", index));
        validateEnums(result, index);
        return result;
    }

    /** 校验 Python loader 中的枚举和非空约束，避免错误 Ground Truth 进入执行阶段。 */
    private void validateEnums(AgentEvalCase item, int index) {
        if (!CASE_TYPES.contains(item.getCaseType())) {
            throw new IllegalArgumentException("case[" + index + "] 的 case_type 不支持: " + item.getCaseType());
        }
        if (!INFORMATION_LEVELS.contains(item.getInformationLevel())) {
            throw new IllegalArgumentException("case[" + index + "] 的 information_level 不支持: "
                + item.getInformationLevel());
        }
        if (!Set.of("agent", "infrastructure_failure_simulation").contains(item.getExecutionMode())) {
            throw new IllegalArgumentException("case[" + index + "] 的 execution_mode 不支持: "
                + item.getExecutionMode());
        }
        if (!Set.of("development", "test").contains(item.getSplit())) {
            throw new IllegalArgumentException("case[" + index + "] 的 split 不支持: " + item.getSplit());
        }
        if (item.getForbiddenBehaviors().isEmpty()) {
            throw new IllegalArgumentException("case[" + index + "].forbidden_behaviors 不能为空");
        }
    }

    private String requiredText(JsonNode node, String field, int index) {
        String value = node.path(field).asText("").trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("case[" + index + "]." + field + " 不能为空");
        }
        return value;
    }

    private String text(JsonNode node, String field, String fallback) {
        return node.path(field).isTextual() ? node.path(field).asText() : fallback;
    }

    private List<String> textList(JsonNode node, String field, int index) {
        JsonNode values = node.path(field);
        if (values.isMissingNode() || values.isNull()) {
            return List.of();
        }
        if (!values.isArray()) {
            throw new IllegalArgumentException("case[" + index + "]." + field + " 必须是数组");
        }
        List<String> result = new ArrayList<>();
        for (JsonNode value : values) {
            if (!value.isTextual()) {
                throw new IllegalArgumentException("case[" + index + "]." + field + " 只能包含字符串");
            }
            result.add(value.asText());
        }
        return result;
    }

    private List<String> joinTextList(JsonNode values, int index, String field) {
        if (!values.isArray()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (JsonNode value : values) {
            result.add(joinText(value, index, field));
        }
        return result;
    }

    private String joinText(JsonNode value, int index, String field) {
        if (value.isTextual() && !value.asText().isBlank()) {
            return value.asText();
        }
        if (value.isArray()) {
            List<String> parts = new ArrayList<>();
            for (JsonNode item : value) {
                if (!item.isTextual() || item.asText().isBlank()) {
                    throw new IllegalArgumentException("case[" + index + "]." + field + " 包含空文本");
                }
                parts.add(item.asText());
            }
            return String.join("\n", parts);
        }
        throw new IllegalArgumentException("case[" + index + "]." + field + " 必须是字符串或字符串数组");
    }
}
