package com.aiagent.agent.conversation.service;

import com.aiagent.agent.config.properties.AppProperties.ConversationProperties;
import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.conversation.api.ConversationResponse;
import com.aiagent.agent.conversation.api.CreateConversationRequest;
import com.aiagent.agent.conversation.api.UpdateConversationRequest;
import com.aiagent.agent.conversation.entity.ConversationEntity;
import com.aiagent.agent.conversation.enums.ConversationMode;
import com.aiagent.agent.conversation.enums.ConversationStatus;
import com.aiagent.agent.conversation.enums.ConversationTitleSource;
import com.aiagent.agent.conversation.repository.ConversationMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * 管理会话的创建、更新、删除和恢复。
 */
@Service
@RequiredArgsConstructor
public class ConversationManagementService {

    private static final String DEFAULT_TITLE = "新对话";

    private final ConversationMapper conversationMapper;
    private final DatabaseOperationExecutor databaseOperationExecutor;
    private final ConversationProperties infrastructureProperties;
    private final Clock clock;

    /** 1、生成会话 ID；2、写入可用会话；3、返回用户可见信息。 */
    public Mono<ConversationResponse> createConversationReactive(UserRequestContext userContext,
        CreateConversationRequest request) {
        return databaseOperationExecutor.executeReactive(() -> {
            Instant now = clock.instant();
            ConversationEntity conversation = new ConversationEntity();
            conversation.setId(UUID.randomUUID().toString());
            conversation.setTenantId(userContext.tenantId());
            conversation.setUserId(userContext.userId());
            conversation.setTitle(normalizeTitle(request == null ? null : request.title()));
            conversation.setTitleSource(resolveInitialTitleSource(request == null ? null : request.title()));
            conversation.setStatus(ConversationStatus.ACTIVE.name());
            conversation.setMode(normalizeMode(request == null ? null : request.mode()));
            conversation.setNextSequence(1);
            conversation.setCreatedAt(now);
            conversation.setUpdatedAt(now);
            conversationMapper.insertConversation(conversation);
            return ConversationResponse.from(conversation);
        });
    }

    /** 创建会话，事务只包含会话表写入。 */
    public ConversationResponse createConversation(UserRequestContext userContext,
        CreateConversationRequest request) {
        return databaseOperationExecutor.execute(() -> {
            Instant now = clock.instant();
            ConversationEntity conversation = new ConversationEntity();
            conversation.setId(UUID.randomUUID().toString());
            conversation.setTenantId(userContext.tenantId());
            conversation.setUserId(userContext.userId());
            conversation.setTitle(normalizeTitle(request == null ? null : request.title()));
            conversation.setTitleSource(resolveInitialTitleSource(request == null ? null : request.title()));
            conversation.setStatus(ConversationStatus.ACTIVE.name());
            conversation.setMode(normalizeMode(request == null ? null : request.mode()));
            conversation.setNextSequence(1);
            conversation.setCreatedAt(now);
            conversation.setUpdatedAt(now);
            conversationMapper.insertConversation(conversation);
            return ConversationResponse.from(conversation);
        });
    }

    /** 1、读取用户选择的模式；2、缺省使用问题排查模式；3、拒绝未知模式。 */
    private String normalizeMode(String mode) {
        if (mode == null || mode.isBlank()) {
            return ConversationMode.PROBLEM.name();
        }
        try {
            return ConversationMode.valueOf(mode.trim().toUpperCase()).name();
        } catch (IllegalArgumentException exception) {
            throw AgentException.invalidRequest("mode 只能是 KNOWLEDGE 或 PROBLEM");
        }
    }

    /** 1、校验更新内容；2、更新标题或归档状态；3、返回最新会话。 */
    public Mono<ConversationResponse> updateConversationReactive(UserRequestContext userContext,
        String conversationId, UpdateConversationRequest request) {
        return databaseOperationExecutor.executeReactive(() -> {
            if (request == null || (request.title() == null && request.archived() == null)) {
                throw AgentException.invalidRequest("至少提供 title 或 archived");
            }
            applyConversationUpdate(userContext, conversationId, request, clock.instant());
            return ConversationResponse.from(getOwnedConversation(userContext, conversationId));
        });
    }

    /** 更新会话标题或归档状态，并返回最新会话。 */
    public ConversationResponse updateConversation(UserRequestContext userContext,
        String conversationId, UpdateConversationRequest request) {
        return databaseOperationExecutor.execute(() -> {
            if (request == null || (request.title() == null && request.archived() == null)) {
                throw AgentException.invalidRequest("至少提供 title 或 archived");
            }
            applyConversationUpdate(userContext, conversationId, request, clock.instant());
            return ConversationResponse.from(getOwnedConversation(userContext, conversationId));
        });
    }

    /** 1、确认会话当前没有执行任务；2、标记为已删除；3、保留恢复时间。 */
    public Mono<Void> deleteConversationReactive(UserRequestContext userContext, String conversationId) {
        return databaseOperationExecutor.executeReactive(() -> {
            int changed = conversationMapper.softDeleteConversation(conversationId,
                userContext.tenantId(), userContext.userId(), clock.instant());
            requireSingleChange(changed, "会话不存在、已删除或正在执行任务");
            return true;
        }).then();
    }

    /** 软删除会话，数据库更新完成后由调用方清理 Redis 缓存。 */
    public void deleteConversation(UserRequestContext userContext, String conversationId) {
        databaseOperationExecutor.execute(() -> {
            int changed = conversationMapper.softDeleteConversation(conversationId,
                userContext.tenantId(), userContext.userId(), clock.instant());
            requireSingleChange(changed, "会话不存在、已删除或正在执行任务");
            return true;
        });
    }

    /** 1、确认会话属于当前用户；2、恢复为可用状态。 */
    public Mono<ConversationResponse> restoreConversationReactive(UserRequestContext userContext,
        String conversationId) {
        return databaseOperationExecutor.executeReactive(() -> {
            int changed = conversationMapper.restoreConversation(conversationId,
                userContext.tenantId(), userContext.userId(), clock.instant());
            requireSingleChange(changed, "待恢复会话不存在");
            return ConversationResponse.from(getOwnedConversation(userContext, conversationId));
        });
    }

    /** 恢复软删除会话，并返回恢复后的会话。 */
    public ConversationResponse restoreConversation(UserRequestContext userContext, String conversationId) {
        return databaseOperationExecutor.execute(() -> {
            int changed = conversationMapper.restoreConversation(conversationId,
                userContext.tenantId(), userContext.userId(), clock.instant());
            requireSingleChange(changed, "待恢复会话不存在");
            return ConversationResponse.from(getOwnedConversation(userContext, conversationId));
        });
    }

    /** 1、计算删除数据保留时间；2、分批清理超过保留时间的会话。 */
    public Mono<Integer> deleteConversationsPastRetentionReactive() {
        Instant deleteBefore = clock.instant()
            .minus(infrastructureProperties.getDeletedConversationRetention());
        return databaseOperationExecutor.executeReactive(() ->
            conversationMapper.deleteConversationsPastRetention(deleteBefore, 100));
    }

    /** 清理超过保留期的已删除会话，单批最多处理一百条。 */
    public int deleteConversationsPastRetention() {
        Instant deleteBefore = clock.instant()
            .minus(infrastructureProperties.getDeletedConversationRetention());
        return databaseOperationExecutor.execute(() ->
            conversationMapper.deleteConversationsPastRetention(deleteBefore, 100));
    }

    /** 1、按需更新标题；2、按需更新归档状态；3、确保会话属于当前用户。 */
    private void applyConversationUpdate(UserRequestContext userContext, String conversationId,
        UpdateConversationRequest request, Instant now) {
        if (request.title() != null) {
            int changed = conversationMapper.renameConversation(conversationId, userContext.tenantId(),
                userContext.userId(), requireTitle(request.title()), now);
            requireSingleChange(changed, "会话不存在");
        }
        if (request.archived() != null) {
            updateArchiveStatus(userContext, conversationId, request.archived(), now);
        }
    }

    /** 1、计算目标状态；2、更新归档信息；3、拒绝修改正在执行任务的会话。 */
    private void updateArchiveStatus(UserRequestContext userContext, String conversationId,
        boolean archived, Instant now) {
        String status = archived ? ConversationStatus.ARCHIVED.name() : ConversationStatus.ACTIVE.name();
        Instant archivedAt = archived ? now : null;
        int changed = conversationMapper.updateArchiveStatus(conversationId, userContext.tenantId(),
            userContext.userId(), status, archivedAt, now);
        requireSingleChange(changed, "会话不存在或正在执行任务");
    }

    /** 1、按用户查询会话；2、不返回其他用户的数据。 */
    private ConversationEntity getOwnedConversation(UserRequestContext userContext, String conversationId) {
        ConversationEntity conversation = conversationMapper.findConversation(
            conversationId, userContext.tenantId(), userContext.userId());
        if (conversation == null) {
            throw AgentException.notFound("会话不存在");
        }
        return conversation;
    }

    /** 1、空标题使用默认值；2、非空标题清理首尾空白。 */
    private String normalizeTitle(String title) {
        return title == null || title.isBlank() ? DEFAULT_TITLE : title.trim();
    }

    /** 空标题允许首轮自动生成，显式标题从创建开始就按用户标题保护。 */
    private String resolveInitialTitleSource(String title) {
        return title == null || title.isBlank()
            ? ConversationTitleSource.DEFAULT.name() : ConversationTitleSource.USER.name();
    }

    /** 异步模型结果只覆盖首轮兜底标题，返回 false 表示标题来源已经变化。 */
    public Mono<Boolean> updateGeneratedTitleReactive(UserRequestContext userContext,
        String conversationId, String title) {
        return databaseOperationExecutor.executeReactive(() -> conversationMapper.updateGeneratedTitle(
            conversationId, userContext.tenantId(), userContext.userId(), title, clock.instant()) == 1);
    }

    /** 1、拒绝空白标题；2、返回清理后的标题。 */
    private String requireTitle(String title) {
        if (title.isBlank()) {
            throw AgentException.invalidRequest("title 不能为空");
        }
        return title.trim();
    }

    /** 1、检查数据库更新数量；2、没有更新时返回明确错误。 */
    private void requireSingleChange(int changed, String message) {
        if (changed != 1) {
            throw AgentException.conflict(message);
        }
    }
}
