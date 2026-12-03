-- 每个问题只保存最新完整压缩历史；原始事件不受压缩影响。
CREATE TABLE problem_context (
    problem_id CHAR(36) NOT NULL COMMENT '所属问题标识',
    conversation_id CHAR(36) NOT NULL COMMENT '所属会话标识',
    history_json MEDIUMTEXT NOT NULL COMMENT '完整压缩历史，不含当前系统提示和运行信息',
    tool_summary MEDIUMTEXT NOT NULL COMMENT '工具摘要结构，仅供后续合并，不重复拼接',
    covered_event_sequence BIGINT NOT NULL COMMENT '已处理到的会话事件序号',
    version BIGINT NOT NULL COMMENT '并发更新版本',
    format_version INT NOT NULL COMMENT '压缩内容格式版本',
    updated_at DATETIME(6) NOT NULL COMMENT 'UTC 更新时间',
    PRIMARY KEY (problem_id),
    KEY idx_context_conversation_problem (conversation_id, problem_id),
    CONSTRAINT fk_context_problem FOREIGN KEY (conversation_id, problem_id)
        REFERENCES problem (conversation_id, id) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '问题最新压缩历史';
