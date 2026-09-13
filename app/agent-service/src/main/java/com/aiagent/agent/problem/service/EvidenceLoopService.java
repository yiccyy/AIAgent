package com.aiagent.agent.problem.service;

import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.problem.entity.PossibleReasonEntity;
import com.aiagent.agent.problem.entity.ReasonEvidenceRelationEntity;
import com.aiagent.agent.problem.enums.ConclusionConfidence;
import com.aiagent.agent.problem.enums.EvidenceRelationType;
import com.aiagent.agent.problem.enums.FinalReasonRole;
import com.aiagent.agent.problem.enums.PossibleReasonStatus;
import com.aiagent.agent.task.entity.AgentEventEntity;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.enums.AgentEventSource;
import com.aiagent.agent.task.enums.AgentEventTargetType;
import com.aiagent.agent.task.enums.AgentEventType;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.time.Instant;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import reactor.core.publisher.Mono;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 三个证据闭环控制工具的持久化门禁。
 *
 * <p>所有 MyBatis 调用均通过数据库专用线程池执行，控制工具只返回 Harness 接受或拒绝，
 * 不直接替模型生成结论。</p>
 */
@Service
@RequiredArgsConstructor
public class EvidenceLoopService {

    private final ConversationMapper conversationMapper;
    private final DatabaseOperationExecutor databaseOperationExecutor;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /** 记录模型提出的待验证原因，为后续证据关联和状态更新建立可追踪的原因实体。 */
    public Mono<ObjectNode> recordPossibleReasonReactive(String taskId, String executorId, long executionVersion,
        int modelRound, JsonNode arguments) {
        return databaseOperationExecutor.executeReactive(() -> transactionTemplate.execute(status ->
            recordPossibleReasonInTransaction(taskId, executorId, executionVersion, modelRound, arguments)));
    }

    /** 记录待验证原因，供 Agent 主循环调用。 */
    public ObjectNode recordPossibleReason(String taskId, String executorId, long executionVersion,
        int modelRound, JsonNode arguments) {
        return databaseOperationExecutor.execute(() -> transactionTemplate.execute(status ->
            recordPossibleReasonInTransaction(taskId, executorId, executionVersion, modelRound, arguments)));
    }

    private ObjectNode recordPossibleReasonInTransaction(String taskId, String executorId, long executionVersion,
        int modelRound, JsonNode arguments) {
            AgentTaskEntity task = lockRunningProblemTask(taskId, executorId, executionVersion);
            if (task == null) {
                return rejected("任务不存在、已结束或未绑定 Problem");
            }
            Instant now = clock.instant();
            String reason = requiredText(arguments, "reason");
            String whyPossible = requiredText(arguments, "whyPossible");
            PossibleReasonEntity entity = new PossibleReasonEntity();
            entity.setTaskId(taskId);
            entity.setProblemId(task.getProblemId());
            entity.setReason(reason);
            entity.setWhyPossible(whyPossible);
            entity.setSupportConditions(jsonArray(arguments, "supportConditions"));
            entity.setExcludeConditions(jsonArray(arguments, "excludeConditions"));
            entity.setStatus(PossibleReasonStatus.PROPOSED);
            entity.setCreatedRound(modelRound);
            entity.setCreatedAt(now);
            entity.setUpdatedAt(now);
            conversationMapper.insertPossibleReason(entity);
            persistEvent(task, executorId, executionVersion, event(taskId, task.getProblemId(),
                AgentEventType.REASON_CREATED, AgentEventTargetType.REASON, entity.getId(),
                "{\"modelRound\":" + modelRound + "}"));
            return accepted("假设已记录", "reasonId", entity.getId(), "status", entity.getStatus().name());
    }

    /** 使用工具证据更新可能原因状态，并保证原因、证据和关系属于同一个问题。 */
    public Mono<ObjectNode> updatePossibleReasonStatusReactive(String taskId, String executorId, long executionVersion,
        int modelRound, JsonNode arguments) {
        return databaseOperationExecutor.executeReactive(() -> transactionTemplate.execute(status ->
            updatePossibleReasonStatusInTransaction(taskId, executorId, executionVersion, modelRound, arguments)));
    }

    /** 更新可能原因状态，供 Agent 主循环调用。 */
    public ObjectNode updatePossibleReasonStatus(String taskId, String executorId, long executionVersion,
        int modelRound, JsonNode arguments) {
        return databaseOperationExecutor.execute(() -> transactionTemplate.execute(status ->
            updatePossibleReasonStatusInTransaction(taskId, executorId, executionVersion, modelRound, arguments)));
    }

    private ObjectNode updatePossibleReasonStatusInTransaction(String taskId, String executorId,
        long executionVersion, int modelRound, JsonNode arguments) {
            AgentTaskEntity task = lockRunningProblemTask(taskId, executorId, executionVersion);
            if (task == null) {
                return rejected("任务不存在、已结束或未绑定 Problem");
            }
            Instant now = clock.instant();
            String problemId = task.getProblemId();
            Long reasonId = requiredLong(arguments, "reasonId");
            EvidenceRelationType relationType = enumValue(arguments, "relation", EvidenceRelationType.class);
            String relationReason = requiredText(arguments, "relationReason");
            List<Long> evidenceIds = requiredLongs(arguments, "evidenceIds");
            PossibleReasonEntity reason = conversationMapper.findPossibleReasonInProblem(taskId, problemId, reasonId);
            if (reason == null) {
                return rejected("假设不存在或不属于当前问题");
            }
            for (Long evidenceId : evidenceIds) {
                if (conversationMapper.findEvidenceInProblem(taskId, problemId, evidenceId) == null) {
                    return rejected("证据不存在或不属于当前问题: " + evidenceId);
                }
                ReasonEvidenceRelationEntity relation = new ReasonEvidenceRelationEntity();
                relation.setTaskId(taskId);
                relation.setProblemId(problemId);
                relation.setReasonId(reasonId);
                relation.setEvidenceId(evidenceId);
                relation.setRelationType(relationType);
                relation.setRelationReason(relationReason);
                relation.setModelRound(modelRound);
                relation.setCreatedAt(now);
                relation.setUpdatedAt(now);
                conversationMapper.upsertReasonEvidenceRelation(relation);
            }
            PossibleReasonStatus nextStatus = calculateStatus(taskId, problemId, reasonId);
            reason.setStatus(nextStatus);
            reason.setFinalRole(null);
            reason.setFinalRank(null);
            reason.setUpdatedAt(now);
            int changed = conversationMapper.updatePossibleReasonStatus(reason);
            if (changed != 1) {
                throw new IllegalArgumentException("假设版本已变化，请基于最新状态重新判断");
            }
            persistEvent(task, executorId, executionVersion, event(taskId, problemId,
                AgentEventType.REASON_STATUS_CHANGED, AgentEventTargetType.REASON, reasonId,
                "{\"status\":\"" + nextStatus + "\"}"));
            return accepted("假设状态已更新", "reasonId", reasonId, "status", nextStatus.name(),
                "evidenceIds", evidenceIds);
    }

    /** 在证据门禁通过后记录最终原因，并将排障结论写入任务结果。 */
    public Mono<ObjectNode> recordFinalReasonReactive(String taskId, String executorId, long executionVersion,
        JsonNode arguments) {
        return databaseOperationExecutor.executeReactive(() -> transactionTemplate.execute(status ->
            recordFinalReasonInTransaction(taskId, executorId, executionVersion, arguments)));
    }

    /** 记录最终原因，供 Agent 主循环调用。 */
    public ObjectNode recordFinalReason(String taskId, String executorId, long executionVersion,
        JsonNode arguments) {
        return databaseOperationExecutor.execute(() -> transactionTemplate.execute(status ->
            recordFinalReasonInTransaction(taskId, executorId, executionVersion, arguments)));
    }

    private ObjectNode recordFinalReasonInTransaction(String taskId, String executorId, long executionVersion,
        JsonNode arguments) {
            AgentTaskEntity task = lockRunningProblemTask(taskId, executorId, executionVersion);
            if (task == null) {
                return rejected("任务不存在或已经结束，不能记录最终原因");
            }
            Instant now = clock.instant();
            String problemId = task.getProblemId();
            Long mainReasonId = requiredLong(arguments, "mainReasonId");
            List<Long> relatedReasonIds = optionalLongs(arguments, "relatedReasonIds");
            List<Long> evidenceIds = requiredLongs(arguments, "evidenceIds");
            ConclusionConfidence confidence = enumValue(arguments, "confidence", ConclusionConfidence.class);
            String nextStep = optionalText(arguments, "nextStep");
            String unconfirmedItems = jsonArray(arguments, "unconfirmedItems");
            List<Long> reasonIds = new ArrayList<>();
            reasonIds.add(mainReasonId);
            reasonIds.addAll(relatedReasonIds);
            if (!allReasonsExist(taskId, problemId, reasonIds)
                || !allEvidenceExist(taskId, problemId, evidenceIds)) {
                return rejected("最终结论引用了不存在或不属于当前问题的假设或证据");
            }
            for (Long reasonId : reasonIds) {
                PossibleReasonEntity reason = conversationMapper.findPossibleReasonInProblem(taskId,
                    problemId, reasonId);
                if (reason.getStatus() == PossibleReasonStatus.CONFLICTED
                    || reason.getStatus() == PossibleReasonStatus.EXCLUDED) {
                    return rejected("最终原因当前处于不可确认状态: " + reasonId);
                }
                if (!hasSupportingEvidence(taskId, problemId, reasonId, evidenceIds)) {
                    return rejected("每个最终原因都必须至少绑定一条 SUPPORT 证据: " + reasonId);
                }
            }
            for (int index = 0; index < reasonIds.size(); index++) {
                PossibleReasonEntity reason = conversationMapper.findPossibleReasonInProblem(taskId,
                    problemId, reasonIds.get(index));
                reason.setStatus(PossibleReasonStatus.FINAL_CANDIDATE);
                reason.setFinalRole(index == 0 ? FinalReasonRole.MAIN : FinalReasonRole.RELATED);
                reason.setFinalRank(index + 1);
                reason.setUpdatedAt(now);
                if (conversationMapper.updatePossibleReasonStatus(reason) != 1) {
                    throw new IllegalArgumentException("最终原因状态已变化，请重新提交");
                }
            }
            if (conversationMapper.updateTaskFinalResult(taskId, confidence.name(), nextStep, unconfirmedItems,
                now) != 1) {
                throw new IllegalArgumentException("任务已结束，不能再记录最终原因");
            }
            persistEvent(task, executorId, executionVersion, event(taskId, problemId,
                AgentEventType.FINAL_REASON_ACCEPTED, AgentEventTargetType.TASK, null,
                "{\"mainReasonId\":" + mainReasonId + "}"));
            return accepted("最终原因已通过证据门禁", "mainReasonId", mainReasonId,
                "relatedReasonIds", relatedReasonIds, "confidence", confidence.name());
    }

    /** 锁定正在执行的问题任务，防止任务结束或执行权失效后继续写入排障结论。 */
    private AgentTaskEntity lockRunningProblemTask(String taskId, String executorId, long executionVersion) {
        var task = conversationMapper.lockTask(taskId);
        return task != null && "RUNNING".equals(task.getStatus()) && task.getProblemId() != null
            && executorId != null && executorId.equals(task.getCurrentExecutorId())
            && executionVersion == task.getExecutionVersion() ? task : null;
    }

    /** 为证据闭环事件分配任务内序号，并保证审计事件与业务状态同事务提交。 */
    private void persistEvent(AgentTaskEntity task, String executorId, long executionVersion,
        AgentEventEntity event) {
        int changed = conversationMapper.increaseTaskEventSequence(task.getId(), executorId, executionVersion);
        if (changed != 1) {
            throw new IllegalArgumentException("当前实例已经失去任务执行权");
        }
        event.setEventSequence(conversationMapper.findNextEventSequence(task.getId()) - 1);
        conversationMapper.insertAgentEvent(event);
    }

    private PossibleReasonStatus calculateStatus(String taskId, String problemId, Long reasonId) {
        boolean support = false;
        boolean exclude = false;
        for (ReasonEvidenceRelationEntity relation : conversationMapper.listReasonEvidenceRelationsInProblem(
            taskId, problemId, reasonId)) {
            support |= relation.getRelationType() == EvidenceRelationType.SUPPORT;
            exclude |= relation.getRelationType() == EvidenceRelationType.EXCLUDE;
        }
        if (support && exclude) {
            return PossibleReasonStatus.CONFLICTED;
        }
        if (support) {
            return PossibleReasonStatus.SUPPORTED;
        }
        if (exclude) {
            return PossibleReasonStatus.EXCLUDED;
        }
        return PossibleReasonStatus.VERIFYING;
    }

    private boolean hasSupportingEvidence(String taskId, String problemId, Long reasonId, List<Long> evidenceIds) {
        Set<Long> allowed = new HashSet<>(evidenceIds);
        return conversationMapper.listReasonEvidenceRelationsInProblem(taskId, problemId, reasonId).stream()
            .anyMatch(relation -> allowed.contains(relation.getEvidenceId())
                && relation.getRelationType() == EvidenceRelationType.SUPPORT);
    }

    private boolean allReasonsExist(String taskId, String problemId, List<Long> reasonIds) {
        return reasonIds.stream().distinct().count() == reasonIds.size()
            && reasonIds.stream().allMatch(id -> conversationMapper.findPossibleReasonInProblem(
                taskId, problemId, id) != null);
    }

    private boolean allEvidenceExist(String taskId, String problemId, List<Long> evidenceIds) {
        return evidenceIds.stream().distinct().count() == evidenceIds.size()
            && evidenceIds.stream().allMatch(id -> conversationMapper.findEvidenceInProblem(
                taskId, problemId, id) != null);
    }

    private AgentEventEntity event(String taskId, String problemId, AgentEventType type,
        AgentEventTargetType targetType,
        Long targetId, String data) {
        AgentEventEntity event = new AgentEventEntity();
        event.setTaskId(taskId);
        event.setProblemId(problemId);
        event.setEventType(type);
        event.setTargetType(targetType);
        event.setTargetId(targetId);
        event.setEventSource(AgentEventSource.HARNESS);
        event.setEventData(data);
        event.setCreatedAt(clock.instant());
        return event;
    }

    private ObjectNode accepted(String description, Object... fields) {
        ObjectNode result = objectMapper.createObjectNode();
        result.put("accepted", true);
        result.put("description", description);
        putFields(result, fields);
        return result;
    }

    private ObjectNode rejected(String description) {
        ObjectNode result = objectMapper.createObjectNode();
        result.put("accepted", false);
        result.put("description", description);
        return result;
    }

    private void putFields(ObjectNode result, Object[] fields) {
        for (int index = 0; index + 1 < fields.length; index += 2) {
            String name = String.valueOf(fields[index]);
            Object value = fields[index + 1];
            result.set(name, objectMapper.valueToTree(value));
        }
    }

    private String requiredText(JsonNode arguments, String name) {
        String value = optionalText(arguments, name);
        if (value == null) {
            throw new IllegalArgumentException("缺少必填字段: " + name);
        }
        return value;
    }

    private String optionalText(JsonNode arguments, String name) {
        JsonNode value = arguments == null ? null : arguments.get(name);
        return value == null || !value.isTextual() || value.asText().isBlank() ? null : value.asText();
    }

    private Long requiredLong(JsonNode arguments, String name) {
        JsonNode value = arguments == null ? null : arguments.get(name);
        if (value == null || !value.isIntegralNumber()) {
            throw new IllegalArgumentException("缺少合法数字字段: " + name);
        }
        return value.longValue();
    }

    private List<Long> requiredLongs(JsonNode arguments, String name) {
        List<Long> values = optionalLongs(arguments, name);
        if (values.isEmpty()) {
            throw new IllegalArgumentException("缺少非空数组字段: " + name);
        }
        return values;
    }

    private List<Long> optionalLongs(JsonNode arguments, String name) {
        JsonNode array = arguments == null ? null : arguments.get(name);
        if (array == null || !array.isArray()) {
            return List.of();
        }
        List<Long> values = new ArrayList<>();
        for (JsonNode item : array) {
            if (!item.isIntegralNumber()) {
                throw new IllegalArgumentException("数组字段包含非法数字: " + name);
            }
            values.add(item.longValue());
        }
        return values;
    }

    private String jsonArray(JsonNode arguments, String name) {
        JsonNode value = arguments == null ? null : arguments.get(name);
        if (value == null || !value.isArray()) {
            return "[]";
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalArgumentException("数组字段无法保存: " + name, exception);
        }
    }

    private <T extends Enum<T>> T enumValue(JsonNode arguments, String name, Class<T> enumType) {
        String value = requiredText(arguments, name).toUpperCase();
        try {
            return Enum.valueOf(enumType, value);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("字段值不合法: " + name, exception);
        }
    }
}
