-- 会话事件和独立事件序号迁移。
-- 事件表是短期记忆的 MySQL 权威来源，Redis 只保存可重建的热缓存。

ALTER TABLE conversation
    ADD COLUMN next_event_sequence BIGINT NOT NULL DEFAULT 1
    COMMENT '下一条会话事件序号';

CREATE TABLE conversation_event (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '事件唯一标识',
    conversation_id CHAR(36) NOT NULL COMMENT '所属会话标识',
    sequence_no BIGINT NOT NULL COMMENT '会话内事件序号',
    task_id CHAR(36) NOT NULL COMMENT '所属任务标识',
    problem_id CHAR(36) NULL COMMENT '所属问题标识',
    event_type VARCHAR(32) NOT NULL COMMENT '事件类型',
    role VARCHAR(20) NOT NULL COMMENT '模型协议角色',
    model_round INT NULL COMMENT '任务内模型请求轮次',
    tool_batch_no INT NULL COMMENT '工具调用批次',
    call_index INT NULL COMMENT '工具在批次内的原始位置',
    content MEDIUMTEXT NULL COMMENT '消息正文或工具结果',
    tool_call_id VARCHAR(160) NULL COMMENT '工具调用标识',
    tool_name VARCHAR(160) NULL COMMENT '工具名称',
    tool_arguments_json MEDIUMTEXT NULL COMMENT '工具调用参数',
    tool_execution_id BIGINT NULL COMMENT '关联工具执行记录',
    status VARCHAR(20) NOT NULL COMMENT '事件状态',
    created_at DATETIME(6) NOT NULL COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_event_conversation_sequence (conversation_id, sequence_no),
    KEY idx_event_task_sequence (task_id, sequence_no),
    KEY idx_event_problem_sequence (problem_id, sequence_no),
    KEY idx_event_tool_call (task_id, tool_call_id),
    CONSTRAINT fk_event_conversation
        FOREIGN KEY (conversation_id) REFERENCES conversation (id) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '可重放的会话事件流';
