package com.aiagent.agent.web.controller;

import com.aiagent.agent.common.user.CurrentUserService;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.conversation.api.ConversationResponse;
import com.aiagent.agent.conversation.api.CreateConversationRequest;
import com.aiagent.agent.conversation.api.MessageResponse;
import com.aiagent.agent.conversation.api.UpdateConversationRequest;
import com.aiagent.agent.conversation.service.ConversationCacheService;
import com.aiagent.agent.conversation.service.ConversationManagementService;
import com.aiagent.agent.conversation.service.ConversationQueryService;
import com.aiagent.agent.task.api.TaskSummaryResponse;
import com.aiagent.agent.task.service.AgentTaskQueryService;

import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 会话生命周期与历史查询接口。
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/conversations")
public class ConversationController {

    private final CurrentUserService currentUserService;
    private final ConversationManagementService conversationManagementService;
    private final ConversationQueryService conversationQueryService;
    private final ConversationCacheService conversationCacheService;
    private final AgentTaskQueryService agentTaskQueryService;

    /** 1、解析身份；2、新建服务端会话。 */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ConversationResponse createConversation(
        @RequestHeader(name = "X-Tenant-Id", required = false) String tenantId,
        @RequestHeader(name = "X-User-Id", required = false) String userId,
        @Valid @RequestBody(required = false) CreateConversationRequest request) {
        return conversationManagementService.createConversation(
            currentUserService.getCurrentUser(tenantId, userId), request);
    }

    /** 1、解析身份和归档筛选；2、分页返回会话列表。 */
    @GetMapping
    public List<ConversationResponse> listConversations(
        @RequestHeader(name = "X-Tenant-Id", required = false) String tenantId,
        @RequestHeader(name = "X-User-Id", required = false) String userId,
        @RequestParam(defaultValue = "active") String status,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "30") int size) {
        return conversationQueryService.listConversations(
            currentUserService.getCurrentUser(tenantId, userId), status, page, size);
    }

    /**
     * 1、验证会话所有权；2、返回当前会话的活动任务和问题状态；
     * 3、供切换会话恢复任务。
     */
    @GetMapping("/{conversationId}")
    public ConversationResponse getConversation(
        @RequestHeader(name = "X-Tenant-Id", required = false) String tenantId,
        @RequestHeader(name = "X-User-Id", required = false) String userId,
        @PathVariable String conversationId) {
        return conversationQueryService.getConversation(
            currentUserService.getCurrentUser(tenantId, userId), conversationId);
    }

    /** 1、验证会话所有权；2、按消息 ID 增量读取历史。 */
    @GetMapping("/{conversationId}/messages")
    public List<MessageResponse> listMessages(
        @RequestHeader(name = "X-Tenant-Id", required = false) String tenantId,
        @RequestHeader(name = "X-User-Id", required = false) String userId,
        @PathVariable String conversationId,
        @RequestParam(required = false) Long afterId,
        @RequestParam(defaultValue = "100") int limit) {
        return conversationQueryService.listMessages(currentUserService.getCurrentUser(tenantId, userId),
            conversationId, afterId, limit);
    }

    /** 1、验证会话所有权；2、批量返回每轮任务的耗时、状态和阶段摘要。 */
    @GetMapping("/{conversationId}/tasks")
    public List<TaskSummaryResponse> listTaskSummaries(
        @RequestHeader(name = "X-Tenant-Id", required = false) String tenantId,
        @RequestHeader(name = "X-User-Id", required = false) String userId,
        @PathVariable String conversationId,
        @RequestParam(defaultValue = "100") int limit) {
        return agentTaskQueryService.listOwnedTaskSummaries(
            currentUserService.getCurrentUser(tenantId, userId), conversationId, limit);
    }

    /** 1、更新名称和归档状态；2、返回最新会话。 */
    @PatchMapping("/{conversationId}")
    public ConversationResponse updateConversation(
        @RequestHeader(name = "X-Tenant-Id", required = false) String tenantId,
        @RequestHeader(name = "X-User-Id", required = false) String userId,
        @PathVariable String conversationId,
        @Valid @RequestBody UpdateConversationRequest request) {
        return conversationManagementService.updateConversation(
            currentUserService.getCurrentUser(tenantId, userId), conversationId, request);
    }

    /** 1、把会话标记为已删除；2、清理 Redis 会话缓存。 */
    @DeleteMapping("/{conversationId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteConversation(
        @RequestHeader(name = "X-Tenant-Id", required = false) String tenantId,
        @RequestHeader(name = "X-User-Id", required = false) String userId,
        @PathVariable String conversationId) {
        UserRequestContext userContext = currentUserService.getCurrentUser(tenantId, userId);
        conversationManagementService.deleteConversation(userContext, conversationId);
        conversationCacheService.clearCache(userContext, conversationId);
    }

    /** 1、验证原所有者；2、恢复软删除会话。 */
    @PostMapping("/{conversationId}/restore")
    public ConversationResponse restoreConversation(
        @RequestHeader(name = "X-Tenant-Id", required = false) String tenantId,
        @RequestHeader(name = "X-User-Id", required = false) String userId,
        @PathVariable String conversationId) {
        return conversationManagementService.restoreConversation(
            currentUserService.getCurrentUser(tenantId, userId), conversationId);
    }
}
