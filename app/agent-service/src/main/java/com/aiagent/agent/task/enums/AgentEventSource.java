package com.aiagent.agent.task.enums;

/**
 * Agent 运行事件的产生来源。
 */
public enum AgentEventSource {

    /** Harness 的校验、状态更新或持久化动作。 */
    HARNESS,

    /** 工具执行线程产生的事件。 */
    WORKER
}
