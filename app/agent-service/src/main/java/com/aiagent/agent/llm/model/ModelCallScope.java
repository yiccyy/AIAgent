package com.aiagent.agent.llm.model;

import lombok.AllArgsConstructor;
import lombok.Getter;

/** 显式传递辅助调用来源，跨线程不依赖 ThreadLocal 自动继承身份。 */
@Getter
@AllArgsConstructor
public class ModelCallScope {
    private final String tenantId;
    private final String conversationId;
    private final String taskId;
    private final String problemId;
    private final String purpose;

    public static ModelCallScope task(String taskId) {
        return new ModelCallScope(null, null, taskId, null, "MAIN_LOOP");
    }

    public static ModelCallScope summaryTask(String taskId) {
        return new ModelCallScope(null, null, taskId, null, "CONTEXT_SUMMARY");
    }

    public static ModelCallScope summaryConversation(String conversationId) {
        return new ModelCallScope(null, conversationId, null, null, "CONTEXT_SUMMARY");
    }

    public static ModelCallScope summaryProblem(String problemId) {
        return new ModelCallScope(null, null, null, problemId, "CONTEXT_SUMMARY");
    }
}
