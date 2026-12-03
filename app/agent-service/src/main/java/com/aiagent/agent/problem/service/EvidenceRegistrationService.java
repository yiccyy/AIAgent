package com.aiagent.agent.problem.service;

import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.problem.entity.EvidenceEntity;
import com.aiagent.agent.task.entity.AgentEventEntity;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.enums.AgentEventSource;
import com.aiagent.agent.task.enums.AgentEventTargetType;
import com.aiagent.agent.task.enums.AgentEventType;
import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.model.ToolResultStatus;
import com.aiagent.agent.tool.service.ToolResultFormatter;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import reactor.core.publisher.Mono;

/**
 * 将成功的工具结果登记为可引用证据，并保证重复完成通知不会重复创建证据。
 */
@Service
@RequiredArgsConstructor
public class EvidenceRegistrationService {

    private static final String RESULT_PATH = "$.result";

    private final ConversationMapper conversationMapper;
    private final DatabaseOperationExecutor databaseOperationExecutor;
    private final TransactionTemplate transactionTemplate;
    private final ToolResultFormatter toolResultFormatter;
    private final Clock clock;

    /** 将成功的外部工具结果登记为可引用证据，保证重复完成通知不会重复创建证据。
     *
     * 注册步骤：1、只处理成功工具结果；2、保存结构化证据；
     * 3、写入证据事件；4、重复通知返回已有证据 ID。
     */
    public Mono<List<Long>> registerSuccessfulEvidenceReactive(String taskId, ToolExecutionResult result) {
        return registerSuccessfulEvidenceReactive(taskId, null, 0, result);
    }

    /** 在任务执行权有效时，才允许为成功工具结果创建 Evidence。 */
    public Mono<List<Long>> registerSuccessfulEvidenceReactive(String taskId, String executorId,
        long executionVersion, ToolExecutionResult result) {
        if (!result.isSuccess() || result.getStatus() != ToolResultStatus.SUCCESS || result.getResult() == null) {
            return Mono.just(List.of());
        }
        return databaseOperationExecutor.executeReactive(() -> transactionTemplate.execute(status ->
            registerInTransaction(taskId, executorId, executionVersion, result)));
    }

    /** 登记成功工具结果，供 Agent 主循环调用。 */
    public List<Long> registerSuccessfulEvidence(String taskId, String executorId,
        long executionVersion, ToolExecutionResult result) {
        if (!result.isSuccess() || result.getStatus() != ToolResultStatus.SUCCESS || result.getResult() == null) {
            return List.of();
        }
        return databaseOperationExecutor.execute(() -> transactionTemplate.execute(status ->
            registerInTransaction(taskId, executorId, executionVersion, result)));
    }

    /** 读取工具审计记录，并按结果路径幂等创建证据，避免重复登记。 */
    private List<Long> registerInTransaction(String taskId, String executorId, long executionVersion,
        ToolExecutionResult result) {
        AgentTaskEntity task = conversationMapper.lockTask(taskId);
        if (task == null || !"RUNNING".equals(task.getStatus())
            || executorId != null && (!executorId.equals(task.getCurrentExecutorId())
            || executionVersion != task.getExecutionVersion())) {
            throw new IllegalStateException("当前实例已经失去任务执行权");
        }
        var execution = conversationMapper.findToolExecution(taskId, result.getToolCallId());
        if (execution == null || execution.getId() == null) {
            return List.of();
        }
        EvidenceEntity existing = conversationMapper.findEvidenceByToolExecutionPath(
            taskId, execution.getId(), RESULT_PATH);
        if (existing != null) {
            return List.of(existing.getId());
        }
        String evidenceText = toolResultFormatter.formatForModel(result);
        String rawResult = result.getResult().toString();
        EvidenceEntity evidence = new EvidenceEntity();
        evidence.setCreatedAt(clock.instant());
        evidence.setTaskId(taskId);
        evidence.setProblemId(task.getProblemId());
        evidence.setToolExecutionId(execution.getId());
        evidence.setSourceType(resolveSourceType(result.getToolName()));
        evidence.setResultPath(RESULT_PATH);
        evidence.setEvidenceSummary(evidenceText);
        evidence.setQueryStartAt(task.getQueryStartAt());
        evidence.setQueryEndAt(task.getQueryEndAt());
        evidence.setContentHash(sha256(rawResult));
        conversationMapper.insertEvidence(evidence);
        persistEvent(task, executorId, executionVersion, createEvidenceEvent(taskId, task.getProblemId(), evidence));
        return List.of(evidence.getId());
    }

    /** 为证据事件分配任务内序号，并与证据写入保持同一事务。 */
    private void persistEvent(AgentTaskEntity task, String executorId, long executionVersion,
        AgentEventEntity event) {
        int changed = conversationMapper.increaseTaskEventSequence(task.getId(), executorId, executionVersion);
        if (changed != 1) {
            throw new IllegalStateException("当前实例已经失去任务执行权");
        }
        event.setEventSequence(conversationMapper.findNextEventSequence(task.getId()) - 1);
        conversationMapper.insertAgentEvent(event);
    }

    /** 根据工具名称识别证据类型，代码和发布证据独立归类，未知工具默认归入日志。 */
    private String resolveSourceType(String toolName) {
        String normalized = toolName == null ? "" : toolName.toLowerCase(Locale.ROOT);
        if (normalized.contains("search_code") || normalized.contains("read_code")) {
            return "CODE";
        }
        if (normalized.contains("release")) {
            return "RELEASE";
        }
        if (normalized.contains("knowledge") || normalized.contains("search_knowledge")) {
            return "KNOWLEDGE";
        }
        if (normalized.contains("metric")) {
            return "METRIC";
        }
        if (normalized.contains("trace")) {
            return "TRACE";
        }
        return "LOG";
    }

    /** 组装证据创建事件，只记录证据主键和来源工具，避免重复写入原始结果。 */
    private AgentEventEntity createEvidenceEvent(String taskId, String problemId, EvidenceEntity evidence) {
        AgentEventEntity event = new AgentEventEntity();
        event.setTaskId(taskId);
        event.setProblemId(problemId);
        event.setEventType(AgentEventType.EVIDENCE_CREATED);
        event.setTargetType(AgentEventTargetType.EVIDENCE);
        event.setTargetId(evidence.getId());
        event.setEventSource(AgentEventSource.HARNESS);
        event.setEventData("{\"toolExecutionId\":" + evidence.getToolExecutionId()
            + ",\"resultPath\":\"" + RESULT_PATH + "\"}");
        event.setCreatedAt(clock.instant());
        return event;
    }

    /** 使用固定 UTF-8 编码生成稳定摘要，用于识别相同证据内容。 */
    private String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("运行环境缺少 SHA-256 算法", exception);
        }
    }
}
