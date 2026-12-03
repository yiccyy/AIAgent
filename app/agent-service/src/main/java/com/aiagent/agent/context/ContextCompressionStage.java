package com.aiagent.agent.context;

/** 上下文压缩阶段，按从低成本到高成本的顺序执行。 */
public enum ContextCompressionStage {
    /** 首先压缩历史工具结果，保留工具调用结构和回读入口。 */
    TOOL_RESULT_AGING,
    /** 工具结果摘要仍不足时，成组移除已被摘要覆盖的旧工具交互。 */
    TOOL_INTERACTION_COLLAPSE,
    /** 最后才使用模型生成全量摘要。 */
    FULL_SUMMARY
}
