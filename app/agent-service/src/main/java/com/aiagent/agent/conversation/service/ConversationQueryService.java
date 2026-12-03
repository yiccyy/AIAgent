package com.aiagent.agent.conversation.service;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.conversation.api.ConversationResponse;
import com.aiagent.agent.conversation.api.MessageResponse;
import com.aiagent.agent.conversation.entity.ConversationEntity;
import com.aiagent.agent.conversation.entity.ConversationEventEntity;
import com.aiagent.agent.conversation.entity.ConversationMessageEntity;
import com.aiagent.agent.conversation.entity.ConversationSummaryEntity;
import com.aiagent.agent.conversation.enums.ConversationStatus;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.problem.service.EvidencePresentationService;

import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * 查询会话、消息和摘要。
 */
@Service
@RequiredArgsConstructor
public class ConversationQueryService {

    private final ConversationMapper conversationMapper;
    private final DatabaseOperationExecutor databaseOperationExecutor;
    private final EvidencePresentationService evidencePresentationService;
    private static final Pattern LEGACY_EVIDENCE_PATTERN = Pattern.compile(
        "\\[证据:\\s*((?:#\\d+\\s*,?\\s*)+)\\]");

    /** 1、校验分页；2、按用户和状态查询；3、转换安全响应。 */
    public Mono<List<ConversationResponse>> listConversationsReactive(UserRequestContext userContext,
        String statusFilter, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        String status = parseStatusFilter(statusFilter);
        return databaseOperationExecutor.executeReactive(() -> conversationMapper.listConversations(
                userContext.tenantId(), userContext.userId(), status, safeSize, (long) safePage * safeSize))
            .map(items -> items.stream().map(ConversationResponse::from).toList());
    }

    /** 分页读取会话列表，供会话查询入口直接返回结果。 */
    public List<ConversationResponse> listConversations(UserRequestContext userContext,
        String statusFilter, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        String status = parseStatusFilter(statusFilter);
        return databaseOperationExecutor.execute(() -> conversationMapper.listConversations(
                userContext.tenantId(), userContext.userId(), status, safeSize, (long) safePage * safeSize)
            .stream().map(ConversationResponse::from).toList());
    }

    /** 1、按会话 ID 校验当前用户归属；2、读取权威活动任务；3、转换为会话详情响应。 */
    public ConversationResponse getConversation(UserRequestContext userContext, String conversationId) {
        return databaseOperationExecutor.execute(() -> ConversationResponse.from(
            getOwnedConversationFromDatabase(userContext, conversationId)));
    }

    /** 1、接受 active、archived、deleted 三种视图；2、拒绝未知筛选值。 */
    private String parseStatusFilter(String statusFilter) {
        String normalized = statusFilter == null ? "active" : statusFilter.trim().toLowerCase();
        return switch (normalized) {
            case "active" -> ConversationStatus.ACTIVE.name();
            case "archived" -> ConversationStatus.ARCHIVED.name();
            case "deleted" -> ConversationStatus.DELETED.name();
            default -> throw AgentException.invalidRequest("status 仅支持 active、archived、deleted");
        };
    }

    /** 1、验证会话所有权；2、分页读取完整消息；3、转换响应。 */
    public Mono<List<MessageResponse>> listMessagesReactive(UserRequestContext userContext, String conversationId,
        Long afterId, int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        return databaseOperationExecutor.executeReactive(() -> {
            getOwnedConversationFromDatabase(userContext, conversationId);
            return conversationMapper.listMessages(conversationId, afterId, safeLimit)
                .stream().map(this::toMessageResponse).toList();
        });
    }

    /** 读取会话消息，先校验归属再执行查询。 */
    public List<MessageResponse> listMessages(UserRequestContext userContext, String conversationId,
        Long afterId, int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        return databaseOperationExecutor.execute(() -> {
            getOwnedConversationFromDatabase(userContext, conversationId);
            return conversationMapper.listMessages(conversationId, afterId, safeLimit)
                .stream().map(this::toMessageResponse).toList();
        });
    }

    /** 兼容历史回答中的内部证据编号，让旧消息也能直接显示来源和关键字段。 */
    private MessageResponse toMessageResponse(ConversationMessageEntity entity) {
        return MessageResponse.from(entity, readableContent(entity));
    }

    /** 在数据库专用线程中转换历史回答，避免终态恢复时把原始编号回填给客户端。 */
    private String readableContent(ConversationMessageEntity entity) {
        if (!"ASSISTANT".equals(entity.getRole()) || entity.getProblemId() == null
            || entity.getContent() == null || !entity.getContent().contains("[证据:")) {
            return entity.getContent();
        }
        Matcher matcher = LEGACY_EVIDENCE_PATTERN.matcher(entity.getContent());
        StringBuffer content = new StringBuffer();
        while (matcher.find()) {
            String readableEvidence = parseEvidenceIds(matcher.group(1), entity);
            String replacement = readableEvidence.isBlank()
                ? "\n  > 依据详情暂不可用"
                : "\n  > 依据：" + readableEvidence;
            matcher.appendReplacement(content, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(content);
        return content.toString();
    }

    /** 仅按当前 Problem 查询旧证据，避免历史编号被跨问题误解析。 */
    private String parseEvidenceIds(String evidenceText, ConversationMessageEntity message) {
        return java.util.Arrays.stream(evidenceText.split(","))
            .map(String::trim)
            .filter(item -> item.startsWith("#"))
            .map(item -> item.substring(1))
            .map(this::parseLong)
            .filter(java.util.Objects::nonNull)
            .map(id -> conversationMapper.findEvidenceInProblem(message.getTaskId(), message.getProblemId(), id))
            .filter(java.util.Objects::nonNull)
            .map(evidencePresentationService::toAnswerEvidence)
            .map(evidencePresentationService::renderEvidence)
            .reduce((left, right) -> left + "；" + right)
            .orElse("");
    }

    /** 过滤历史脏数据中的非法编号，非法编号不参与任何证据查询。 */
    private Long parseLong(String value) {
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    /** 1、读取可以进入上下文的消息；2、返回不可变列表。 */
    public Mono<List<ConversationMessageEntity>> listContextMessagesReactive(String conversationId) {
        return databaseOperationExecutor.executeReactive(() -> List.copyOf(
            conversationMapper.listContextMessages(conversationId)));
    }

    /** 1、读取完整消息历史；2、供 Redis 缓存重新生成和摘要使用。 */
    public Mono<List<ConversationMessageEntity>> listAllMessagesReactive(String conversationId) {
        return databaseOperationExecutor.executeReactive(() -> List.copyOf(
            conversationMapper.listAllMessages(conversationId)));
    }

    /** 读取完整会话消息，供上下文和摘要构建使用。 */
    public List<ConversationMessageEntity> listAllMessages(String conversationId) {
        return databaseOperationExecutor.execute(() -> List.copyOf(
            conversationMapper.listAllMessages(conversationId)));
    }

    /** 读取完整会话事件，缓存失效时用于重建模型可重放上下文。 */
    public Mono<List<ConversationEventEntity>> listAllEventsReactive(String conversationId) {
        return databaseOperationExecutor.executeReactive(() -> List.copyOf(
            conversationMapper.listConversationEvents(conversationId)));
    }

    /** 读取完整会话事件，供同步上下文回源使用。 */
    public List<ConversationEventEntity> listAllEvents(String conversationId) {
        return databaseOperationExecutor.execute(() -> List.copyOf(
            conversationMapper.listConversationEvents(conversationId)));
    }

    /** 读取单个任务的事件，供 MySQL 提交后的 Redis 追加使用。 */
    public List<ConversationEventEntity> listTaskEvents(String taskId) {
        return databaseOperationExecutor.execute(() -> List.copyOf(
            conversationMapper.listTaskConversationEvents(taskId)));
    }

    /** 1、限定会话读取单条消息；2、不存在时返回空结果。 */
    public Mono<Optional<ConversationMessageEntity>> findMessageReactive(String conversationId, Long messageId) {
        return databaseOperationExecutor.executeReactive(() -> Optional.ofNullable(
            conversationMapper.findMessage(conversationId, messageId)).map(entity -> {
                entity.setContent(readableContent(entity));
                return entity;
            }));
    }

    /** 1、读取最新摘要；2、允许尚无摘要时返回空。 */
    public Mono<Optional<ConversationSummaryEntity>> findLatestSummaryReactive(String conversationId) {
        return databaseOperationExecutor.executeReactive(() -> Optional.ofNullable(
            conversationMapper.findLatestSummary(conversationId)));
    }

    /** 读取最新会话摘要，没有摘要时返回空 Optional。 */
    public Optional<ConversationSummaryEntity> findLatestSummary(String conversationId) {
        return databaseOperationExecutor.execute(() -> Optional.ofNullable(
            conversationMapper.findLatestSummary(conversationId)));
    }

    /** 1、按当前用户读取会话；2、不存在时返回未找到。 */
    public Mono<ConversationEntity> getOwnedConversationReactive(UserRequestContext userContext,
        String conversationId) {
        return databaseOperationExecutor.executeReactive(() ->
            getOwnedConversationFromDatabase(userContext, conversationId));
    }

    /** 1、限定租户和用户查询；2、不暴露其他用户的数据是否存在。 */
    private ConversationEntity getOwnedConversationFromDatabase(UserRequestContext userContext,
        String conversationId) {
        ConversationEntity conversation = conversationMapper.findConversation(
            conversationId, userContext.tenantId(), userContext.userId());
        if (conversation == null) {
            throw AgentException.notFound("会话不存在");
        }
        return conversation;
    }
}
