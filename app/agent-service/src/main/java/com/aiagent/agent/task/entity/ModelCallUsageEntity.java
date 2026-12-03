package com.aiagent.agent.task.entity;

import java.time.Instant;
import lombok.Data;

/**
 * 单次模型调用的用量和耗时记录。
 *
 * <p>为什么单独建表：任务级累计值无法识别缺失用量，
 * 也无法定位具体哪一轮模型调用变慢。</p>
 */
@Data
public class ModelCallUsageEntity {

    private Long id;
    private String taskId;
    private int modelRequestNumber;
    private String usageSource;
    private Integer promptTokens;
    private Integer completionTokens;
    private Integer totalTokens;
    private Long firstTokenDurationMs;
    private long durationMs;
    private String status;
    private String errorType;
    private Instant startedAt;
    private Instant completedAt;
    private Instant updatedAt;
}
