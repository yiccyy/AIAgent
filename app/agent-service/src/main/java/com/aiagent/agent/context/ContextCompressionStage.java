package com.aiagent.agent.context;

/** 上下文压缩阶段，按从低成本到高成本的顺序执行。 */
public enum ContextCompressionStage {
    /** 首先压缩历史工具结果，保留工具调用结构和回读入口。 */
    TOOL_RESULT_AGING,
    /** 后续阶段将按模型轮次折叠历史对话。 */
    CONVERSATION_ROUND_COLLAPSE,
    /** 最后才使用模型生成全量摘要。 */
    FULL_SUMMARY
}
