package com.aiagent.agent.observability.management;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.Getter;

/** 单次阶段的不可变关联与真实起点，终态确认防止取消和完成重复更新。 */
@Getter
public final class ObservedStage {
    private final String nodeId;
    private final String taskId;
    private final String type;
    private final Integer modelRound;
    private final String toolCallId;
    private final Instant startedAt;
    private final long startedNanos;
    private final AtomicBoolean finished = new AtomicBoolean();

    /** 创建独立节点，不使用时间排序猜测轮次或工具归属。 */
    public ObservedStage(String taskId, String type, Integer modelRound, String toolCallId) {
        this(UUID.randomUUID().toString(), taskId, type, modelRound, toolCallId, Instant.now());
    }

    /** 兼容已有显式端点，未知时间保持为空，不通过耗时倒推。 */
    ObservedStage(String nodeId, String taskId, String type, Integer modelRound, String toolCallId,
        Instant startedAt) {
        this.nodeId = nodeId;
        this.taskId = taskId;
        this.type = type;
        this.modelRound = modelRound;
        this.toolCallId = toolCallId;
        this.startedAt = startedAt;
        this.startedNanos = System.nanoTime();
    }

    /** 仅第一个终态有权写入，避免完成与取消互相覆盖。 */
    boolean finish() {
        return finished.compareAndSet(false, true);
    }
}
