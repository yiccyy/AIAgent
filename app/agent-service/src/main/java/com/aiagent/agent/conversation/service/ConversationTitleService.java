package com.aiagent.agent.conversation.service;

import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.properties.AppProperties.AgentPromptProperties;
import com.aiagent.agent.llm.ConversationTitleGenerator;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.ModelCallScope;
import com.aiagent.agent.task.model.TaskStartResult;

import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/** 使用独立小模型异步生成首轮会话标题，失败时保留确定性的兜底标题。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationTitleService {

    private final ConversationTitleGenerator titleGenerator;
    private final ConversationManagementService conversationManagementService;
    private final AgentPromptProperties promptProperties;

    /**
     * 启动标题生成但不等待结果。
     * 执行步骤：1、判断首轮自动标题；2、异步调用标题小模型；3、仅覆盖兜底标题。
     *
     * <p>为什么不阻塞任务：标题属于导航信息，供应商失败不能影响排障主链路。</p>
     */
    public void startTitleGeneration(UserRequestContext userContext, TaskStartResult taskStartResult,
        String userContent) {
        if (!taskStartResult.titleGenerationNeeded()) {
            return;
        }
        String conversationId = taskStartResult.task().getConversationId();
        generateTitleReactive(userContext, conversationId, userContent)
            .subscribe(changed -> log.debug("会话标题生成完成，conversationId={}，changed={}",
                    conversationId, changed),
                exception -> log.warn("会话标题生成失败，已保留兜底标题，conversationId={}",
                    conversationId, exception));
    }

    /** 1、裁剪首条输入；2、生成并清理标题；3、通过标题来源条件安全落库。 */
    public Mono<Boolean> generateTitleReactive(UserRequestContext userContext,
        String conversationId, String userContent) {
        List<LlmMessage> messages = List.of(
            LlmMessage.system(promptProperties.getTitleSystemPrompt()),
            LlmMessage.user(limitCodePoints(normalizeSpaces(userContent),
                promptProperties.getTitleMaxInputCodePoints())));
        ModelCallScope scope = new ModelCallScope(userContext.tenantId(), conversationId, null, null,
            "CONVERSATION_TITLE");
        return titleGenerator.generateTitleReactive(messages, promptProperties.getTitleMaxOutputTokens(), scope)
            .map(this::normalizeGeneratedTitle)
            .flatMap(title -> conversationManagementService.updateGeneratedTitleReactive(
                userContext, conversationId, title));
    }

    /** 清理模型常见包装并二次限长，避免模型偶发不遵循短标题约束。 */
    private String normalizeGeneratedTitle(String rawTitle) {
        String title = normalizeSpaces(rawTitle)
            .replaceFirst("^(?:会话)?标题\\s*[:：]\\s*", "")
            .replaceFirst("^[`*#\\\"'“‘]+", "")
            .replaceFirst("[`*#\\\"'”’。！？!?；;，,：:]+$", "")
            .trim();
        if (title.isBlank()) {
            throw new IllegalStateException("模型返回了空会话标题");
        }
        return limitCodePoints(title, promptProperties.getTitleMaxCodePoints());
    }

    /** 把多行和连续空白压成单个空格，减少无效 Token。 */
    private String normalizeSpaces(String value) {
        return value == null ? "" : value.trim().replaceAll("\\s+", " ");
    }

    /** 按 Unicode 字符裁剪，避免把中文或表情截成无效代理项。 */
    private String limitCodePoints(String value, int maximum) {
        int count = value.codePointCount(0, value.length());
        return count <= maximum ? value : value.substring(0, value.offsetByCodePoints(0, maximum));
    }
}
