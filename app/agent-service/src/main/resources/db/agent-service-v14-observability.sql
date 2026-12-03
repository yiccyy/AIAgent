-- 观测增量结构：显式迁移执行，应用启动不创建或修改表。
CREATE TABLE admin_account (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '管理员标识',
    username VARCHAR(64) NOT NULL COMMENT '管理账号',
    password_hash VARCHAR(256) NOT NULL COMMENT '带盐密码慢哈希',
    tenant_id VARCHAR(64) NOT NULL COMMENT '唯一授权租户',
    status VARCHAR(20) NOT NULL COMMENT '账号状态',
    created_at DATETIME(6) NOT NULL COMMENT '创建绝对时间',
    PRIMARY KEY (id), UNIQUE KEY uk_admin_username (username)
) COMMENT='观测管理员';
CREATE TABLE admin_session (
    token_hash CHAR(64) NOT NULL COMMENT '随机会话摘要',
    account_id BIGINT NOT NULL COMMENT '管理员标识',
    csrf_hash CHAR(64) NOT NULL COMMENT '防跨站令牌摘要',
    created_at DATETIME(6) NOT NULL COMMENT '创建时间',
    last_seen_at DATETIME(6) NOT NULL COMMENT '最后访问时间',
    expires_at DATETIME(6) NOT NULL COMMENT '空闲截止时间',
    absolute_expires_at DATETIME(6) NOT NULL COMMENT '绝对截止时间',
    PRIMARY KEY (token_hash), KEY idx_session_expiry (expires_at)
) COMMENT='观测管理会话';
CREATE TABLE admin_audit (
    id CHAR(36) NOT NULL COMMENT '审计标识',
    account_id BIGINT NULL COMMENT '管理员标识',
    tenant_id VARCHAR(64) NULL COMMENT '授权租户',
    action VARCHAR(40) NOT NULL COMMENT '操作分类',
    target_hash CHAR(64) NULL COMMENT '对象摘要',
    result VARCHAR(20) NOT NULL COMMENT '操作结果',
    created_at DATETIME(6) NOT NULL COMMENT '操作时间',
    PRIMARY KEY (id), KEY idx_audit_tenant_time (tenant_id, created_at)
) COMMENT='只追加管理审计';
CREATE TABLE model_call_observation (
    call_id CHAR(36) NOT NULL COMMENT '独立模型调用标识',
    tenant_id VARCHAR(64) NOT NULL COMMENT '可信租户',
    conversation_id CHAR(36) NULL COMMENT '关联会话',
    task_id CHAR(36) NULL COMMENT '关联任务',
    model_round INT NULL COMMENT '仅主循环轮次',
    purpose VARCHAR(32) NOT NULL COMMENT '主循环摘要标题或评测用途',
    provider VARCHAR(128) NULL COMMENT '提供方',
    model VARCHAR(128) NULL COMMENT '模型名称',
    prompt_hash CHAR(64) NULL COMMENT '提示词摘要',
    status VARCHAR(20) NOT NULL COMMENT '调用生命周期',
    usage_source VARCHAR(20) NOT NULL DEFAULT 'UNAVAILABLE' COMMENT '用量来源',
    prompt_tokens INT NULL COMMENT '供应商输入用量',
    completion_tokens INT NULL COMMENT '供应商输出用量',
    total_tokens INT NULL COMMENT '供应商总用量',
    first_text_ms BIGINT NULL COMMENT '首文本耗时毫秒',
    duration_ms BIGINT NULL COMMENT '调用耗时毫秒',
    error_class VARCHAR(64) NULL COMMENT '有限异常分类',
    started_at DATETIME(6) NOT NULL COMMENT '调用开始时间',
    completed_at DATETIME(6) NULL COMMENT '调用结束时间',
    updated_at DATETIME(6) NOT NULL COMMENT '更新时间',
    PRIMARY KEY (call_id), UNIQUE KEY uk_call_round (task_id,purpose,model_round),
    KEY idx_call_tenant_time (tenant_id,started_at,purpose,status)
) COMMENT='全用途模型观测';
CREATE TABLE task_observation (
    task_id CHAR(36) NOT NULL COMMENT '任务标识',
    tenant_id VARCHAR(64) NOT NULL COMMENT '可信租户',
    first_answer_ms BIGINT NULL COMMENT '服务端成功写出首段耗时',
    first_answer_at DATETIME(6) NULL COMMENT '首段发送时间',
    updated_at DATETIME(6) NOT NULL COMMENT '更新时间',
    PRIMARY KEY(task_id), KEY idx_task_observation_tenant (tenant_id,updated_at)
) COMMENT='任务首段可见回答观测';
CREATE TABLE task_stage_observation (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '阶段标识',
    tenant_id VARCHAR(64) NOT NULL COMMENT '可信租户',
    task_id CHAR(36) NOT NULL COMMENT '任务标识',
    stage_type VARCHAR(40) NOT NULL COMMENT '阶段分类',
    status VARCHAR(20) NOT NULL COMMENT '阶段状态',
    duration_ms BIGINT NULL COMMENT '真实耗时',
    token_before INT NULL COMMENT '压缩前估算',
    token_after INT NULL COMMENT '压缩后估算',
    token_budget INT NULL COMMENT '本次上下文预算',
    result_count INT NULL COMMENT '实际结果数',
    created_at DATETIME(6) NOT NULL COMMENT '阶段发生时间',
    PRIMARY KEY(id), KEY idx_stage_tenant_task (tenant_id,task_id,id)
) COMMENT='上下文检索阶段观测';
CREATE TABLE task_feedback (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '反馈标识',
    tenant_id VARCHAR(64) NOT NULL COMMENT '授权租户',
    task_id CHAR(36) NOT NULL COMMENT '任务标识',
    label VARCHAR(32) NOT NULL COMMENT '人工确认解决未解决或不确定',
    version INT NOT NULL COMMENT '乐观锁版本',
    created_at DATETIME(6) NOT NULL COMMENT '首次标注时间',
    updated_at DATETIME(6) NOT NULL COMMENT '最后修改时间',
    PRIMARY KEY(id), UNIQUE KEY uk_feedback_task (tenant_id,task_id)
) COMMENT='当前人工反馈';
CREATE TABLE task_feedback_audit (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '历史标识',
    tenant_id VARCHAR(64) NOT NULL COMMENT '授权租户',
    task_id CHAR(36) NOT NULL COMMENT '任务标识',
    actor VARCHAR(64) NOT NULL COMMENT '管理账号',
    old_label VARCHAR(32) NULL COMMENT '修改前标签',
    new_label VARCHAR(32) NOT NULL COMMENT '修改后标签',
    version INT NOT NULL COMMENT '本次反馈版本',
    created_at DATETIME(6) NOT NULL COMMENT '变更时间',
    PRIMARY KEY(id), KEY idx_feedback_history (tenant_id,task_id,id)
) COMMENT='不可覆盖人工反馈历史';
CREATE TABLE evaluation_run (
    id CHAR(36) NOT NULL COMMENT '评测运行标识',
    tenant_id VARCHAR(64) NOT NULL COMMENT '已验证租户',
    dataset_version VARCHAR(128) NOT NULL COMMENT '样本集版本',
    implementation_hash VARCHAR(128) NOT NULL COMMENT '实现版本',
    source_hash CHAR(64) NOT NULL COMMENT '导入文件摘要',
    sample_count INT NOT NULL COMMENT '已核验样本数',
    passed_count INT NOT NULL COMMENT '通过样本数',
    created_at DATETIME(6) NOT NULL COMMENT '导入时间',
    PRIMARY KEY(id), KEY idx_evaluation_tenant (tenant_id,created_at)
) COMMENT='显式导入评测结果';
CREATE TABLE model_price (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '价格版本标识',
    provider VARCHAR(128) NOT NULL COMMENT '提供方',
    model VARCHAR(128) NOT NULL COMMENT '模型',
    currency VARCHAR(8) NOT NULL COMMENT '币种',
    input_price DECIMAL(20,10) NOT NULL COMMENT '每价格单位输入价格',
    output_price DECIMAL(20,10) NOT NULL COMMENT '每价格单位输出价格',
    token_unit BIGINT NOT NULL COMMENT '价格单位的令牌数量',
    effective_from DATETIME(6) NOT NULL COMMENT '生效时间',
    effective_to DATETIME(6) NULL COMMENT '失效时间',
    version VARCHAR(64) NOT NULL COMMENT '价格版本',
    PRIMARY KEY(id), KEY idx_model_price (provider,model,effective_from)
) COMMENT='不可原地改写的模型价格版本';
ALTER TABLE agent_task ADD COLUMN mode_snapshot VARCHAR(20) NULL COMMENT '创建时的会话模式';
CREATE INDEX idx_task_observation_time ON agent_task (tenant_id,started_at,id);
CREATE INDEX idx_task_observation_completed ON agent_task (tenant_id,completed_at,id);
-- 历史用量保留真实数值，但不猜测旧提供方和用途；新主循环记录排除旧表同轮，防止双算。
CREATE VIEW observation_model_view AS
SELECT call_id,tenant_id,conversation_id,task_id,model_round,purpose,provider,model,status,usage_source,
    prompt_tokens,completion_tokens,total_tokens,first_text_ms,duration_ms,error_class,started_at,completed_at
FROM model_call_observation
UNION ALL
SELECT CONCAT('legacy-',u.id),t.tenant_id,t.conversation_id,u.task_id,u.model_request_number,
    'LEGACY_UNKNOWN',NULL,NULL,u.status,u.usage_source,u.prompt_tokens,u.completion_tokens,u.total_tokens,
    u.first_token_duration_ms,u.duration_ms,u.error_type,u.started_at,u.completed_at
FROM model_call_usage u JOIN agent_task t ON t.id=u.task_id
WHERE NOT EXISTS (SELECT 1 FROM model_call_observation n WHERE n.task_id=u.task_id
    AND n.purpose='MAIN_LOOP' AND n.model_round=u.model_request_number);

-- 状态历史只记录新版本实际发生的迁移，旧问题不从当前状态倒推。
CREATE TABLE problem_status_observation (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '迁移标识',
    tenant_id VARCHAR(64) NOT NULL COMMENT '可信租户',
    problem_id CHAR(36) NOT NULL COMMENT '问题标识',
    task_id CHAR(36) NULL COMMENT '触发任务',
    old_status VARCHAR(20) NULL COMMENT '迁移前状态',
    new_status VARCHAR(20) NOT NULL COMMENT '迁移后状态',
    created_at DATETIME(6) NOT NULL COMMENT '实际迁移时间',
    PRIMARY KEY(id), KEY idx_problem_status_time (tenant_id,created_at,problem_id)
) COMMENT='问题状态观测历史';
CREATE TABLE tool_batch_observation (
    tenant_id VARCHAR(64) NOT NULL COMMENT '可信租户',
    task_id CHAR(36) NOT NULL COMMENT '任务标识',
    batch_no INT NOT NULL COMMENT '工具所属模型轮次',
    planned_count INT NOT NULL COMMENT '计划调用数',
    barrier_status VARCHAR(20) NOT NULL COMMENT '完成回填或中止',
    started_at DATETIME(6) NOT NULL COMMENT '批次开始',
    completed_at DATETIME(6) NOT NULL COMMENT '屏障结束',
    duration_ms BIGINT NOT NULL COMMENT '批次墙钟耗时',
    PRIMARY KEY(task_id,batch_no), KEY idx_batch_tenant (tenant_id,started_at)
) COMMENT='真实批次屏障观测';
