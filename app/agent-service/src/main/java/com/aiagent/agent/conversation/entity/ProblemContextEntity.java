package com.aiagent.agent.conversation.entity;

import java.time.Instant;
import lombok.Data;

/** 每个问题只保存一份最新压缩历史；内容和处理位置必须一起更新。 */
@Data
public class ProblemContextEntity {
    private String problemId;
    private String conversationId;
    private String historyJson = "[]";
    /** 摘要结构供后续增量合并使用，恢复时不重复拼接到消息中。 */
    private String toolSummary = "";
    private long coveredEventSequence;
    private long version;
    private int formatVersion = 1;
    private Instant updatedAt;
}
