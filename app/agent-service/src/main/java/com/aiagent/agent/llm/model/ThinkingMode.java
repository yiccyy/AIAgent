package com.aiagent.agent.llm.model;

/**
 * 单轮模型请求的思考模式。
 *
 * <p>FAST 用于优先返回首个可见内容，DEEP 只在主循环识别到确定性复杂信号后启用。</p>
 */
public enum ThinkingMode {

    /** 关闭供应商思考模式，优先降低首字延迟。 */
    FAST,

    /** 启用供应商思考模式，给复杂或异常分支更多推理预算。 */
    DEEP
}
