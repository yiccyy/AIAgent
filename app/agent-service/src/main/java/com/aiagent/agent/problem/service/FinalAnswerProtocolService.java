package com.aiagent.agent.problem.service;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.problem.entity.EvidenceEntity;
import com.aiagent.agent.task.enums.TaskOutcome;
import com.aiagent.agent.task.model.AnswerClaim;
import com.aiagent.agent.task.model.AnswerEvidence;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 最终回答协议校验器。
 *
 * <p>模型只能提交 JSON 断言，Harness 负责校验证据归属并重新渲染用户回答，
 * 避免把模型自由文本直接当成已证实结论。</p>
 */
@Service
@RequiredArgsConstructor
public class FinalAnswerProtocolService {

    private static final Set<String> CLAIM_TYPES = Set.of("FACT", "CONCLUSION", "LIMITATION", "NEXT_STEP");
    private static final int MAX_CLAIMS = 20;
    private static final int MAX_CLAIM_LENGTH = 2000;
    private static final int MAX_EVIDENCE_PER_CLAIM = 8;

    private final ConversationMapper conversationMapper;
    private final DatabaseOperationExecutor databaseOperationExecutor;
    private final ObjectMapper objectMapper;
    private final EvidencePresentationService evidencePresentationService;

    /**
     * 校验模型最终 JSON 并生成安全回答。
     * 执行步骤：1、解析断言数组；2、校验每条断言的证据 ID；
     * 3、按当前 Problem 查询证据；
     * 4、由 Harness 统一渲染回答，避免模型追加未登记事实。
     */
    public ValidatedAnswer validate(String taskId, String problemId, TaskOutcome outcome, String modelContent) {
        if (problemId == null || problemId.isBlank()) {
            throw AgentException.conflict("问题排查回答缺少 Problem 标识");
        }
        JsonNode root = parseRoot(modelContent);
        JsonNode claimsNode = root.get("claims");
        if (claimsNode == null || !claimsNode.isArray() || claimsNode.isEmpty()
            || claimsNode.size() > MAX_CLAIMS) {
            throw AgentException.conflict("最终回答必须包含 1 到 " + MAX_CLAIMS + " 条断言");
        }
        List<AnswerClaim> claims = new ArrayList<>();
        boolean hasConclusion = false;
        for (int index = 0; index < claimsNode.size(); index++) {
            JsonNode claimNode = claimsNode.get(index);
            AnswerClaim claim = parseClaim(index + 1, claimNode);
            claim = claim.withEvidences(validateEvidence(taskId, problemId, claim));
            hasConclusion |= "CONCLUSION".equals(claim.type());
            claims.add(claim);
        }
        if (outcome == TaskOutcome.RESOLVED && !hasConclusion) {
            throw AgentException.conflict("解决问题的最终回答必须包含 CONCLUSION 断言");
        }
        return new ValidatedAnswer(renderAnswer(claims), claims);
    }

    /** 解析模型返回的 JSON，兼容模型偶尔添加的 Markdown 代码围栏。 */
    private JsonNode parseRoot(String modelContent) {
        if (modelContent == null || modelContent.isBlank()) {
            throw AgentException.conflict("最终回答为空，无法建立证据链");
        }
        String content = modelContent.trim();
        if (content.startsWith("```")) {
            int firstLineEnd = content.indexOf('\n');
            int lastFence = content.lastIndexOf("```");
            if (firstLineEnd > 0 && lastFence > firstLineEnd) {
                content = content.substring(firstLineEnd + 1, lastFence).trim();
            }
        }
        try {
            JsonNode root = objectMapper.readTree(content);
            if (root == null || !root.isObject()) {
                throw AgentException.conflict("最终回答必须是 JSON 对象");
            }
            return root;
        } catch (JacksonException exception) {
            throw AgentException.conflict("最终回答不是合法 JSON，请按回答协议重新提交");
        }
    }

    /** 解析单条断言，断言类型决定是否强制绑定证据。 */
    private AnswerClaim parseClaim(int claimNo, JsonNode claimNode) {
        if (claimNode == null || !claimNode.isObject()) {
            throw AgentException.conflict("第 " + claimNo + " 条回答断言格式错误");
        }
        String type = text(claimNode, "type").toUpperCase();
        String text = text(claimNode, "text");
        if (!CLAIM_TYPES.contains(type)) {
            throw AgentException.conflict("第 " + claimNo + " 条回答断言类型不合法");
        }
        if (text.length() > MAX_CLAIM_LENGTH) {
            throw AgentException.conflict("第 " + claimNo + " 条回答断言过长");
        }
        JsonNode evidenceNode = claimNode.get("evidenceIds");
        if (evidenceNode == null || !evidenceNode.isArray()) {
            throw AgentException.conflict("第 " + claimNo + " 条回答断言缺少 evidenceIds");
        }
        List<Long> evidenceIds = new ArrayList<>();
        Set<Long> uniqueIds = new HashSet<>();
        evidenceNode.forEach(node -> {
            if (!node.isIntegralNumber() || node.asLong() <= 0 || !uniqueIds.add(node.asLong())) {
                throw AgentException.conflict("第 " + claimNo + " 条回答断言包含非法证据 ID");
            }
            evidenceIds.add(node.asLong());
        });
        if (!"LIMITATION".equals(type) && evidenceIds.isEmpty()) {
            throw AgentException.conflict("第 " + claimNo + " 条非限制性断言必须引用证据");
        }
        if (evidenceIds.size() > MAX_EVIDENCE_PER_CLAIM) {
            throw AgentException.conflict("第 " + claimNo + " 条回答断言引用证据过多");
        }
        return new AnswerClaim(claimNo, type, text, evidenceIds);
    }

    /** 证据必须属于当前 Problem，不能因为证据 ID 存在就允许跨问题引用。 */
    private List<AnswerEvidence> validateEvidence(String taskId, String problemId, AnswerClaim claim) {
        List<AnswerEvidence> evidences = new ArrayList<>();
        for (Long evidenceId : claim.evidenceIds()) {
            EvidenceEntity evidence = databaseOperationExecutor.execute(() ->
                conversationMapper.findEvidenceInProblem(taskId, problemId, evidenceId));
            if (evidence == null) {
                throw AgentException.conflict("第 " + claim.claimNo()
                    + " 条断言引用了不属于当前问题的证据");
            }
            evidences.add(evidencePresentationService.toAnswerEvidence(evidence));
        }
        return List.copyOf(evidences);
    }

    /** 由 Harness 统一添加证据摘要，确保用户看到的依据来自已验证记录。 */
    private String renderAnswer(List<AnswerClaim> claims) {
        return claims.stream().map(claim -> {
            String evidenceText = claim.evidences().stream()
                .map(this::renderEvidence)
                .reduce((left, right) -> left + "；" + right).orElse("");
            return "- " + claim.text() + (evidenceText.isBlank() ? "" : "\n  > 依据：" + evidenceText);
        }).reduce((left, right) -> left + "\n" + right).orElseThrow();
    }

    /** 把来源、时间和关键字段压缩为一行，便于用户先读结论再读依据。 */
    private String renderEvidence(AnswerEvidence evidence) {
        return evidencePresentationService.renderEvidence(evidence);
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw AgentException.conflict("回答断言缺少合法字段: " + field);
        }
        return value.asText().trim();
    }

    /** 校验完成后的回答，供任务事件和数据库事务共同使用。 */
    public static final class ValidatedAnswer {

        private final String content;
        private final List<AnswerClaim> claims;

        public ValidatedAnswer(String content, List<AnswerClaim> claims) {
            this.content = content;
            this.claims = List.copyOf(claims);
        }

        public String content() {
            return content;
        }

        public List<AnswerClaim> claims() {
            return claims;
        }
    }
}
