package com.aiagent.agent.conversation.entity;

import java.time.Instant;
import lombok.Data;

/**
 * 会话事件记录，保存模型交互的可重放事实。
 *
 * <p>该记录与面向用户展示的 conversation_message 分离，原因是工具调用和工具结果
 * 不适合压缩成一条普通消息，但必须保持原始顺序和调用关联。</p>
 */
@Data
public class ConversationEventEntity {

    private Long id;
    private String conversationId;
    private long sequenceNo;
    private String taskId;
    private String problemId;
    private String eventType;
    private String role;
    private Integer modelRound;
    private Integer toolBatchNo;
    private Integer callIndex;
    private String content;
    private String toolCallId;
    private String toolName;
    private String toolArgumentsJson;
    /** 工具执行表关联出的隐藏快照引用，不写入正常工具结果正文。 */
    private String snapshotKey;
    private Long toolExecutionId;
    private String status;
    private Instant createdAt;
}
