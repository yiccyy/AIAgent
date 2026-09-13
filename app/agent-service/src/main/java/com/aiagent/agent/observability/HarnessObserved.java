package com.aiagent.agent.observability;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记需要统一记录方法耗时的 Harness 边界方法。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface HarnessObserved {

    /** 事件前缀，例如 TASK_RUN 或 MCP_TOOL。 */
    String event();
}
