-- Agent Service 完整数据库结构。
-- 本文件由公司数据库平台发布，应用启动时不会自动执行或修改数据库结构。
-- 后续字段、索引和表结构变更必须同步更新本文件，并通过数据库平台发布。

CREATE TABLE conversation (
    id CHAR(36) NOT NULL COMMENT '会话唯一标识',
    tenant_id VARCHAR(64) NOT NULL COMMENT '租户唯一标识',
    user_id VARCHAR(64) NOT NULL COMMENT '用户唯一标识',
    title VARCHAR(120) NOT NULL COMMENT '会话标题',
    status VARCHAR(20) NOT NULL COMMENT '会话状态',
    mode VARCHAR(20) NOT NULL DEFAULT 'PROBLEM' COMMENT '会话模式：KNOWLEDGE、PROBLEM',
    active_task_id CHAR(36) NULL COMMENT '当前正在执行的任务标识',
    active_problem_id CHAR(36) NULL COMMENT '当前问题标识',
    next_sequence BIGINT NOT NULL DEFAULT 1 COMMENT '下一条消息序号',
    next_event_sequence BIGINT NOT NULL DEFAULT 1 COMMENT '下一条会话事件序号',
    version BIGINT NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    created_at DATETIME(6) NOT NULL COMMENT '创建时间',
    updated_at DATETIME(6) NOT NULL COMMENT '最后更新时间',
    archived_at DATETIME(6) NULL COMMENT '归档时间',
    deleted_at DATETIME(6) NULL COMMENT '逻辑删除时间',
    PRIMARY KEY (id),
    KEY idx_conversation_owner_updated (tenant_id, user_id, status, updated_at, id),
    KEY idx_conversation_deleted_at (deleted_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '会话主表';

CREATE TABLE conversation_message (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '消息唯一标识',
    conversation_id CHAR(36) NOT NULL COMMENT '所属会话标识',
    sequence_no BIGINT NOT NULL COMMENT '会话内消息序号',
    task_id CHAR(36) NULL COMMENT '关联任务标识',
    problem_id CHAR(36) NULL COMMENT '所属问题标识，按问题隔离排障上下文',
    previous_message_id BIGINT NULL COMMENT '上一条消息标识',
    role VARCHAR(20) NOT NULL COMMENT '消息角色',
    status VARCHAR(20) NOT NULL COMMENT '消息状态',
    content MEDIUMTEXT NOT NULL COMMENT '消息内容',
    included_in_context TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否进入后续模型上下文',
    created_at DATETIME(6) NOT NULL COMMENT '创建时间',
    completed_at DATETIME(6) NULL COMMENT '完成时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_message_conversation_sequence (conversation_id, sequence_no),
    KEY idx_message_conversation_id (conversation_id, id),
    KEY idx_message_task_id (task_id),
    KEY idx_message_problem_sequence (problem_id, sequence_no),
    CONSTRAINT fk_message_conversation
        FOREIGN KEY (conversation_id) REFERENCES conversation (id) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '会话消息表';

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

CREATE TABLE agent_task (
    id CHAR(36) NOT NULL COMMENT '任务唯一标识',
    conversation_id CHAR(36) NOT NULL COMMENT '所属会话标识',
    problem_id CHAR(36) NULL COMMENT '所属问题标识，历史数据回填完成后改为非空',
    tenant_id VARCHAR(64) NOT NULL COMMENT '租户唯一标识',
    user_id VARCHAR(64) NOT NULL COMMENT '用户唯一标识',
    user_message_id BIGINT NOT NULL COMMENT '用户消息标识',
    assistant_message_id BIGINT NOT NULL COMMENT '助手消息占位标识',
    idempotency_key VARCHAR(128) NULL COMMENT '幂等请求标识',
    status VARCHAR(20) NOT NULL COMMENT '任务状态：RUNNING、COMPLETED、FAILED、CANCELLED、INTERRUPTED',
    outcome VARCHAR(32) NULL COMMENT '任务结果：CONTINUE、NEED_USER_CONFIRMATION、RESOLVED、UNABLE_TO_CONFIRM',
    current_stage VARCHAR(40) NULL COMMENT '任务当前阶段',
    checkpoint VARCHAR(64) NULL COMMENT '任务执行断点',
    system_prompt_hash CHAR(64) NOT NULL COMMENT '实际使用的系统提示词 SHA-256 哈希',
    system_prompt_content MEDIUMTEXT NOT NULL COMMENT '实际使用的系统提示词内容',
    model_request_count INT NOT NULL DEFAULT 0 COMMENT '模型请求次数',
    cancel_requested TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否收到取消请求',
    error_code VARCHAR(64) NULL COMMENT '失败错误码',
    error_message VARCHAR(1000) NULL COMMENT '脱敏后的失败信息',
    confidence VARCHAR(32) NULL COMMENT '任务结论可信程度',
    next_step TEXT NULL COMMENT '任务下一步建议',
    unconfirmed_items JSON NULL COMMENT '任务尚未确认的内容',
    query_timezone VARCHAR(64) NULL COMMENT '本次任务查询使用的时区',
    query_start_at DATETIME(6) NULL COMMENT '本次任务查询开始时间',
    query_end_at DATETIME(6) NULL COMMENT '本次任务查询结束时间',
    current_executor_id VARCHAR(128) NULL COMMENT '当前持有执行权的实例标识',
    execution_version BIGINT NOT NULL DEFAULT 0 COMMENT '执行权版本',
    execution_deadline_at DATETIME(6) NULL COMMENT '执行权截止时间',
    stop_reason VARCHAR(64) NULL COMMENT '任务停止原因',
    next_event_sequence BIGINT NOT NULL DEFAULT 1 COMMENT '下一个任务事件序号',
    heartbeat_deadline_at DATETIME(6) NOT NULL COMMENT '任务心跳截止时间',
    started_at DATETIME(6) NOT NULL COMMENT '任务开始时间',
    completed_at DATETIME(6) NULL COMMENT '任务完成时间',
    updated_at DATETIME(6) NOT NULL COMMENT '最后更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_task_idempotency (conversation_id, idempotency_key),
    KEY idx_task_owner_id (tenant_id, user_id, id),
    KEY idx_task_heartbeat (status, heartbeat_deadline_at),
    KEY idx_task_problem_status (problem_id, status, id),
    UNIQUE KEY uk_task_problem (id, problem_id),
    CONSTRAINT fk_task_conversation
        FOREIGN KEY (conversation_id) REFERENCES conversation (id) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '智能体任务表';

CREATE TABLE task_answer_claim (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '回答断言唯一标识',
    task_id CHAR(36) NOT NULL COMMENT '所属任务标识',
    problem_id CHAR(36) NOT NULL COMMENT '所属问题标识',
    claim_no INT NOT NULL COMMENT '回答中的断言顺序',
    claim_type VARCHAR(20) NOT NULL COMMENT '断言类型：FACT、ROOT_CAUSE、NOT_CONFIRMED、NEXT_STEP',
    claim_text TEXT NOT NULL COMMENT '经过 Harness 校验的断言内容',
    created_at DATETIME(6) NOT NULL COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_answer_claim_task_no (task_id, claim_no),
    UNIQUE KEY uk_answer_claim_task_problem (id, problem_id),
    KEY idx_answer_claim_problem_task (problem_id, task_id, claim_no),
    CONSTRAINT fk_answer_claim_task_problem
        FOREIGN KEY (task_id, problem_id) REFERENCES agent_task (id, problem_id) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '任务最终回答断言表';

CREATE TABLE tool_execution (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '工具执行记录唯一标识',
    task_id CHAR(36) NOT NULL COMMENT '所属任务标识',
    problem_id CHAR(36) NULL COMMENT '所属问题标识',
    tool_call_id VARCHAR(160) NOT NULL COMMENT '模型生成的工具调用标识',
    tool_name VARCHAR(160) NOT NULL COMMENT '工具名称',
    arguments_json MEDIUMTEXT NULL COMMENT '脱敏后的工具参数 JSON',
    result_sent_to_model MEDIUMTEXT NULL COMMENT '发送给模型的限长工具结果',
    result_path VARCHAR(512) NULL COMMENT '完整结果在对象存储中的地址',
    result_hash CHAR(64) NULL COMMENT '完整结果 SHA-256 哈希',
    result_size BIGINT NULL COMMENT '完整结果大小，单位字节',
    result_expires_at DATETIME(6) NULL COMMENT '完整结果过期时间',
    query_timezone VARCHAR(64) NULL COMMENT '工具查询使用的时区',
    query_start_at DATETIME(6) NULL COMMENT '工具查询开始时间',
    query_end_at DATETIME(6) NULL COMMENT '工具查询结束时间',
    status VARCHAR(20) NOT NULL COMMENT '工具状态：PENDING、RUNNING、SUCCEEDED、FAILED、TIMEOUT、REJECTED、CANCELLED、UNKNOWN',
    error_type VARCHAR(64) NULL COMMENT '错误类型',
    error_message VARCHAR(1000) NULL COMMENT '脱敏后的错误信息',
    attempts INT NOT NULL DEFAULT 0 COMMENT '实际调用尝试次数',
    duration_ms BIGINT NULL COMMENT '工具调用耗时，单位毫秒',
    requested_schema_hash CHAR(64) NULL COMMENT '任务工具快照要求的工具定义 SHA-256 哈希',
    actual_schema_hash CHAR(64) NULL COMMENT 'MCP 服务实际执行时的工具定义 SHA-256 哈希',
    arguments_hash CHAR(64) NULL COMMENT '标准化参数 JSON 的 SHA-256 哈希',
    started_at DATETIME(6) NULL COMMENT '实际开始调用工具的时间',
    completed_at DATETIME(6) NULL COMMENT '工具调用结束并完成状态记录的时间',
    created_at DATETIME(6) NOT NULL COMMENT '创建时间',
    updated_at DATETIME(6) NOT NULL COMMENT '最后更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_tool_task_call (task_id, tool_call_id),
    UNIQUE KEY uk_tool_problem (id, problem_id),
    KEY idx_tool_task_id (task_id),
    KEY idx_tool_problem_id (problem_id),
    KEY idx_tool_status_updated (status, updated_at),
    CONSTRAINT fk_tool_task
        FOREIGN KEY (task_id) REFERENCES agent_task (id) ON DELETE CASCADE,
    CONSTRAINT fk_tool_task_problem
        FOREIGN KEY (task_id, problem_id) REFERENCES agent_task (id, problem_id) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '工具执行审计表';

CREATE TABLE possible_reason (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    task_id CHAR(36) NOT NULL COMMENT '所属任务标识',
    problem_id CHAR(36) NULL COMMENT '所属问题标识',
    reason TEXT NOT NULL COMMENT '可能原因描述',
    why_possible TEXT NOT NULL COMMENT '为什么认为这个原因有可能',
    support_conditions JSON NULL COMMENT '假设成立时预期看到的支持条件',
    exclude_conditions JSON NULL COMMENT '假设不成立时预期看到的排除条件',
    status VARCHAR(32) NOT NULL DEFAULT 'PROPOSED' COMMENT '假设状态',
    final_role VARCHAR(32) NULL COMMENT '最终原因角色：MAIN / RELATED',
    final_rank INT UNSIGNED NULL COMMENT '最终原因排序',
    created_round INT UNSIGNED NOT NULL COMMENT '创建假设时的模型轮次',
    version INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    created_at DATETIME(6) NOT NULL COMMENT '创建时间（UTC 数值）',
    updated_at DATETIME(6) NOT NULL COMMENT '更新时间（UTC 数值）',
    PRIMARY KEY (id),
    KEY idx_reason_task_status (task_id, status, id),
    KEY idx_reason_problem_status (problem_id, status, id),
    UNIQUE KEY uk_reason_problem (id, problem_id),
    KEY idx_reason_task_final (task_id, final_role, final_rank),
    CONSTRAINT fk_reason_task
        FOREIGN KEY (task_id) REFERENCES agent_task (id) ON DELETE CASCADE,
    CONSTRAINT fk_reason_task_problem
        FOREIGN KEY (task_id, problem_id) REFERENCES agent_task (id, problem_id) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'Agent 可能原因表';

CREATE TABLE evidence (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    task_id CHAR(36) NOT NULL COMMENT '所属任务标识',
    problem_id CHAR(36) NULL COMMENT '所属问题标识',
    tool_execution_id BIGINT NOT NULL COMMENT '证据来自哪次工具执行',
    source_type VARCHAR(20) NOT NULL DEFAULT 'LOG' COMMENT '证据来源：LOG、METRIC、TRACE',
    result_path VARCHAR(512) NULL COMMENT '证据在原始工具结果中的位置',
    evidence_summary TEXT NOT NULL COMMENT 'Harness 根据工具结果生成的证据摘要',
    query_start_at DATETIME(6) NULL COMMENT '本次工具查询开始时间',
    query_end_at DATETIME(6) NULL COMMENT '本次工具查询结束时间',
    data_start_time DATETIME(6) NULL COMMENT '证据对应数据的开始时间',
    data_end_time DATETIME(6) NULL COMMENT '证据对应数据的结束时间',
    content_hash CHAR(64) NOT NULL COMMENT '原始证据片段 SHA-256 哈希',
    created_at DATETIME(6) NOT NULL COMMENT '创建时间（UTC 数值）',
    PRIMARY KEY (id),
    KEY idx_evidence_task_tool (task_id, tool_execution_id, id),
    KEY idx_evidence_problem_tool (problem_id, tool_execution_id, id),
    UNIQUE KEY uk_evidence_problem (id, problem_id),
    KEY idx_evidence_tool (tool_execution_id),
    CONSTRAINT fk_evidence_task
        FOREIGN KEY (task_id) REFERENCES agent_task (id) ON DELETE CASCADE,
    CONSTRAINT fk_evidence_tool
        FOREIGN KEY (tool_execution_id) REFERENCES tool_execution (id) ON DELETE CASCADE,
    CONSTRAINT fk_evidence_task_problem
        FOREIGN KEY (task_id, problem_id) REFERENCES agent_task (id, problem_id) ON DELETE CASCADE,
    CONSTRAINT fk_evidence_tool_problem
        FOREIGN KEY (tool_execution_id, problem_id) REFERENCES tool_execution (id, problem_id) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'Agent 证据表';

CREATE TABLE task_answer_claim_evidence (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '回答断言证据关系唯一标识',
    task_id CHAR(36) NOT NULL COMMENT '所属任务标识',
    problem_id CHAR(36) NOT NULL COMMENT '所属问题标识',
    claim_id BIGINT NOT NULL COMMENT '回答断言标识',
    evidence_id BIGINT NOT NULL COMMENT '证据标识',
    created_at DATETIME(6) NOT NULL COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_answer_claim_evidence (claim_id, evidence_id),
    KEY idx_answer_claim_evidence_problem (problem_id, evidence_id),
    CONSTRAINT fk_answer_claim_evidence_task_problem
        FOREIGN KEY (task_id, problem_id) REFERENCES agent_task (id, problem_id) ON DELETE CASCADE,
    CONSTRAINT fk_answer_claim_evidence_claim
        FOREIGN KEY (claim_id, problem_id) REFERENCES task_answer_claim (id, problem_id) ON DELETE CASCADE,
    CONSTRAINT fk_answer_claim_evidence_evidence
        FOREIGN KEY (evidence_id, problem_id) REFERENCES evidence (id, problem_id) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '回答断言与证据关系表';

CREATE TABLE reason_evidence_relation (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    task_id CHAR(36) NOT NULL COMMENT '所属任务标识',
    problem_id CHAR(36) NULL COMMENT '所属问题标识',
    reason_id BIGINT NOT NULL COMMENT '假设 ID',
    evidence_id BIGINT NOT NULL COMMENT '证据 ID',
    relation_type VARCHAR(32) NOT NULL COMMENT '证据关系：SUPPORT / EXCLUDE / UNCLEAR',
    relation_reason TEXT NOT NULL COMMENT '关系判断说明',
    model_round INT UNSIGNED NOT NULL COMMENT '做出判断时的模型轮次',
    version INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    created_at DATETIME(6) NOT NULL COMMENT '创建时间（UTC 数值）',
    updated_at DATETIME(6) NOT NULL COMMENT '更新时间（UTC 数值）',
    PRIMARY KEY (id),
    UNIQUE KEY uk_reason_evidence (reason_id, evidence_id),
    KEY idx_relation_task_reason (task_id, reason_id, relation_type, id),
    KEY idx_relation_task_evidence (task_id, evidence_id, relation_type, id),
    KEY idx_relation_problem_reason (problem_id, reason_id, relation_type, id),
    KEY idx_relation_problem_evidence (problem_id, evidence_id, relation_type, id),
    CONSTRAINT fk_relation_task
        FOREIGN KEY (task_id) REFERENCES agent_task (id) ON DELETE CASCADE,
    CONSTRAINT fk_relation_reason
        FOREIGN KEY (reason_id) REFERENCES possible_reason (id) ON DELETE CASCADE,
    CONSTRAINT fk_relation_evidence
        FOREIGN KEY (evidence_id) REFERENCES evidence (id) ON DELETE CASCADE,
    CONSTRAINT fk_relation_task_problem
        FOREIGN KEY (task_id, problem_id) REFERENCES agent_task (id, problem_id) ON DELETE CASCADE,
    CONSTRAINT fk_relation_reason_problem
        FOREIGN KEY (reason_id, problem_id) REFERENCES possible_reason (id, problem_id) ON DELETE CASCADE,
    CONSTRAINT fk_relation_evidence_problem
        FOREIGN KEY (evidence_id, problem_id) REFERENCES evidence (id, problem_id) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'Agent 假设与证据关系表';

CREATE TABLE agent_event (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    task_id CHAR(36) NOT NULL COMMENT '所属任务标识',
    problem_id CHAR(36) NULL COMMENT '所属问题标识',
    event_sequence BIGINT NOT NULL COMMENT 'Task 内递增事件序号',
    event_type VARCHAR(64) NOT NULL COMMENT '运行事件类型',
    target_type VARCHAR(32) NULL COMMENT '事件目标类型',
    target_id BIGINT NULL COMMENT '事件目标 ID',
    event_source VARCHAR(32) NOT NULL COMMENT '事件来源：MODEL / HARNESS / WORKER / RECOVERY',
    event_data JSON NULL COMMENT '事件附加数据',
    publish_status VARCHAR(20) NOT NULL DEFAULT 'PENDING' COMMENT '发布状态：PENDING、PUBLISHING、PUBLISHED',
    publish_attempts INT NOT NULL DEFAULT 0 COMMENT '事件发布尝试次数',
    publish_executor_id VARCHAR(128) NULL COMMENT '当前发布实例标识',
    publish_version BIGINT NOT NULL DEFAULT 0 COMMENT '事件发布版本',
    publish_deadline_at DATETIME(6) NULL COMMENT '事件发布租约截止时间',
    next_publish_at DATETIME(6) NULL COMMENT '下次发布时间',
    published_at DATETIME(6) NULL COMMENT '事件成功发布时间',
    last_publish_error VARCHAR(1000) NULL COMMENT '最近一次发布错误',
    created_at DATETIME(6) NOT NULL COMMENT '事件时间（UTC 数值）',
    PRIMARY KEY (id),
    KEY idx_agent_event_task_time (task_id, id),
    KEY idx_agent_event_task_type (task_id, event_type, id),
    KEY idx_agent_event_publish (publish_status, next_publish_at, id),
    KEY idx_agent_event_target (target_type, target_id, id),
    UNIQUE KEY uk_agent_event_task_sequence (task_id, event_sequence),
    CONSTRAINT fk_agent_event_task
        FOREIGN KEY (task_id) REFERENCES agent_task (id) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'Agent 运行事件表';

CREATE TABLE conversation_summary (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '摘要唯一标识',
    conversation_id CHAR(36) NOT NULL COMMENT '所属会话标识',
    content MEDIUMTEXT NOT NULL COMMENT '摘要内容',
    tool_summary MEDIUMTEXT NOT NULL COMMENT '工具结果压缩摘要',
    last_summarized_sequence BIGINT NOT NULL COMMENT '最后已摘要的消息序号',
    summarized_message_count INT NOT NULL COMMENT '本次摘要覆盖的消息数量',
    created_at DATETIME(6) NOT NULL COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_summary_conversation_last_message (conversation_id, last_summarized_sequence),
    KEY idx_summary_latest (conversation_id, last_summarized_sequence),
    CONSTRAINT fk_summary_conversation
        FOREIGN KEY (conversation_id) REFERENCES conversation (id) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '会话摘要表';

CREATE TABLE problem (
    id CHAR(36) NOT NULL COMMENT '问题唯一标识',
    conversation_id CHAR(36) NOT NULL COMMENT '所属会话标识',
    tenant_id VARCHAR(64) NOT NULL COMMENT '租户唯一标识',
    user_id VARCHAR(64) NOT NULL COMMENT '用户唯一标识',
    title VARCHAR(120) NOT NULL COMMENT '问题标题',
    status VARCHAR(20) NOT NULL COMMENT '问题状态：OPEN、WAITING_USER、PAUSED、RESOLVED、CLOSED',
    current_stage VARCHAR(40) NOT NULL COMMENT '当前阶段：INIT、FIND_START_POINT、COLLECT_EVIDENCE、ANALYZE、FINISH',
    timezone VARCHAR(64) NOT NULL COMMENT '问题时间范围使用的时区',
    event_start_at DATETIME(6) NULL COMMENT '问题发生开始时间',
    event_end_at DATETIME(6) NULL COMMENT '问题发生结束时间',
    problem_summary MEDIUMTEXT NULL COMMENT '问题摘要',
    next_step TEXT NULL COMMENT '下一步排查动作',
    conclusion MEDIUMTEXT NULL COMMENT '问题结论',
    confidence VARCHAR(32) NULL COMMENT '结论可信程度',
    waiting_type VARCHAR(64) NULL COMMENT '等待用户类型',
    waiting_data JSON NULL COMMENT '等待用户确认所需数据',
    waiting_task_id CHAR(36) NULL COMMENT '触发等待的任务标识',
    waiting_problem_version BIGINT NULL COMMENT '等待确认时的问题版本',
    version BIGINT NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    created_at DATETIME(6) NOT NULL COMMENT '创建时间',
    updated_at DATETIME(6) NOT NULL COMMENT '更新时间',
    closed_at DATETIME(6) NULL COMMENT '关闭时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_problem_conversation_id (conversation_id, id),
    KEY idx_problem_owner_status (tenant_id, user_id, status, updated_at, id),
    KEY idx_problem_conversation_status (conversation_id, status, updated_at, id),
    CONSTRAINT fk_problem_conversation
        FOREIGN KEY (conversation_id) REFERENCES conversation (id) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '持续问题表';

CREATE TABLE problem_target (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '问题目标唯一标识',
    problem_id CHAR(36) NOT NULL COMMENT '所属问题标识',
    target_type VARCHAR(20) NOT NULL COMMENT '目标类型：SERVICE、DATABASE、CACHE、MQ、OTHER',
    target_id VARCHAR(160) NOT NULL COMMENT '目标标识',
    role VARCHAR(20) NOT NULL COMMENT '目标角色：PRIMARY、DEPENDENCY、SUSPECTED',
    status VARCHAR(20) NOT NULL COMMENT '目标状态：CANDIDATE、CONFIRMED、REJECTED',
    reason TEXT NULL COMMENT '目标进入问题范围的原因',
    created_at DATETIME(6) NOT NULL COMMENT '创建时间',
    updated_at DATETIME(6) NOT NULL COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_problem_target (problem_id, target_type, target_id, role),
    KEY idx_problem_target_status (problem_id, status, id),
    CONSTRAINT fk_problem_target_problem
        FOREIGN KEY (problem_id) REFERENCES problem (id) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '问题排查目标表';

CREATE TABLE problem_reference (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '文档引用唯一标识',
    problem_id CHAR(36) NOT NULL COMMENT '所属问题标识',
    document_id VARCHAR(160) NOT NULL COMMENT '知识文档标识',
    reference_type VARCHAR(32) NOT NULL COMMENT '引用类型',
    reason TEXT NULL COMMENT '引用文档的原因',
    created_at DATETIME(6) NOT NULL COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_problem_reference (problem_id, document_id, reference_type),
    KEY idx_problem_reference_problem (problem_id, id),
    CONSTRAINT fk_problem_reference_problem
        FOREIGN KEY (problem_id) REFERENCES problem (id) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '问题知识文档引用表';
